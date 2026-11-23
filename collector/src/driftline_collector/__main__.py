"""Command line: `python -m driftline_collector {sync,run-once,run,review,diff,extract}`."""

import argparse
import collections
import datetime
import json
import logging
import os
import signal
import sys
import threading
from pathlib import Path

import httpx
import psycopg
import redis

from .changelog import split_entries
from .config import Settings
from .extract import Extractor, hold_reasons
from .llm import GeminiClient, ResponseCache
from .registry import load_registry
from .review import decide, describe, find_group, interactive, pending_groups
from .runner import run_forever, run_once
from .specdiff import diff_specs
from .sync import sync_sources

log = logging.getLogger("driftline_collector")


def main(argv: list[str] | None = None) -> int:
    parser = argparse.ArgumentParser(prog="driftline-collector")
    sub = parser.add_subparsers(dest="command", required=True)
    sub.add_parser("sync", help="mirror sources.yml into the sources table")
    once = sub.add_parser("run-once", help="sync, then check every due source once")
    once.add_argument("--all", action="store_true", help="check every source, due or not")
    sub.add_parser("run", help="sync, then keep checking sources as they fall due")
    review = sub.add_parser("review", help="review changes held for review (interactive without options)")
    review.add_argument("--list", action="store_true", help="list held changes and exit")
    review.add_argument("--accept", metavar="ID", help="accept the held change whose id starts with ID")
    review.add_argument("--reject", metavar="ID", help="reject the held change whose id starts with ID")
    review.add_argument("--note", help="reviewer's note, with --accept or --reject")
    review.add_argument("--type", dest="change_type", help="corrected change type, with --accept")
    diff = sub.add_parser("diff", help="compare two local OpenAPI JSON files and print the changes (no database)")
    diff.add_argument("old", type=Path)
    diff.add_argument("new", type=Path)
    extract = sub.add_parser("extract", help="run the LLM on a local Markdown changelog and print the result")
    extract.add_argument("file", type=Path)
    extract.add_argument("--vendor", required=True)
    extract.add_argument("--heading", help="only entries under this exact heading, e.g. 'Version 2026-03-10'")
    args = parser.parse_args(argv)

    if args.command == "diff":
        return _diff(args.old, args.new)

    configure_logging(os.environ.get("LOG_FORMAT", "text"))
    logging.getLogger("httpx").setLevel(logging.WARNING)
    settings = Settings()

    if args.command == "extract":
        return _extract(settings, args.file, args.vendor, args.heading)

    with psycopg.connect(settings.conninfo(), autocommit=True) as conn:
        if args.command == "review":
            return _review(conn, args)
        registry = load_registry(settings.sources_file)
        extractor = build_extractor(settings)
        with httpx.Client(timeout=settings.http_timeout_seconds) as client:
            sync_sources(conn, registry)
            if args.command == "run-once":
                for outcome in run_once(conn, client, registry, settings, force=args.all, extractor=extractor):
                    detail = f" ({outcome.error})" if outcome.error else ""
                    if outcome.result == "changed":
                        detail = f" ({outcome.changes} changes stored, {outcome.held} held for review)"
                    print(f"{outcome.source_key}: {outcome.result}{detail}")
            elif args.command == "run":
                stop = threading.Event()
                for sig in (signal.SIGINT, signal.SIGTERM):
                    signal.signal(sig, lambda *_: stop.set())
                run_forever(conn, client, registry, settings, stop, extractor)
    return 0


class JsonFormatter(logging.Formatter):
    """One JSON object per line (Stage 5 structured logs), with the same fields as the API's: time, level, logger."""

    def format(self, record: logging.LogRecord) -> str:
        entry = {
            "@timestamp": datetime.datetime.fromtimestamp(record.created, datetime.UTC).isoformat(),
            "log.level": record.levelname,
            "log.logger": record.name,
            "message": record.getMessage(),
            "service.name": "driftline-collector",
        }
        if record.exc_info:
            entry["error.stack_trace"] = self.formatException(record.exc_info)
        return json.dumps(entry, ensure_ascii=False)


def configure_logging(fmt: str) -> None:
    handler = logging.StreamHandler()
    if fmt == "json":
        handler.setFormatter(JsonFormatter())
    else:
        handler.setFormatter(logging.Formatter("%(asctime)s %(levelname)s %(name)s: %(message)s"))
    logging.basicConfig(level=logging.INFO, handlers=[handler], force=True)


def build_extractor(settings: Settings) -> Extractor | None:
    key = settings.gemini_api_key.get_secret_value()
    if not key:
        log.warning("GEMINI_API_KEY is not set: changelog sources with new entries will fail until it is")
        return None
    client = redis.Redis(
        host=settings.redis_host,
        port=settings.redis_port,
        password=settings.redis_password.get_secret_value() or None,
        socket_timeout=2,
        socket_connect_timeout=2,
    )
    return Extractor(
        GeminiClient(
            key,
            settings.llm_model,
            settings.llm_thinking_level,
            settings.llm_timeout_seconds,
            settings.llm_min_interval_seconds,
        ),
        ResponseCache(client),
    )


def _review(conn: psycopg.Connection, args: argparse.Namespace) -> int:
    if args.list:
        groups = pending_groups(conn)
        for group in groups:
            print(describe(group) + "\n")
        print(f"{len(groups)} changes waiting for review.")
        return 0
    ref = args.accept or args.reject
    if ref:
        if args.accept and args.reject:
            print("give --accept or --reject, not both", file=sys.stderr)
            return 2
        try:
            group = find_group(conn, ref)
            rows = decide(conn, group, accept=bool(args.accept), note=args.note, change_type=args.change_type)
        except (LookupError, ValueError) as exc:
            print(exc, file=sys.stderr)
            return 1
        print(f"{'accepted' if args.accept else 'rejected'} {rows} rows")
        return 0
    interactive(conn)
    return 0


def _diff(old: Path, new: Path) -> int:
    changes = diff_specs(json.loads(old.read_bytes()), json.loads(new.read_bytes()))
    for change in changes:
        print(f"{change.change_type:<11} {change.summary}")
    counts = collections.Counter(change.change_type for change in changes)
    print(f"{len(changes)} changes: " + ", ".join(f"{n} {kind}" for kind, n in counts.most_common()))
    return 0


def _extract(settings: Settings, path: Path, vendor: str, heading: str | None) -> int:
    extractor = build_extractor(settings)
    if extractor is None:
        return 1
    entries = [e for e in split_entries(path.read_text(encoding="utf-8")) if heading is None or e.heading == heading]
    for entry in entries:
        result = extractor.extract(vendor, entry)
        print(f"== {entry.text.splitlines()[0][:100]}")
        if result.problem:
            print(f"   would be held: {result.problem}")
        for change in result.changes:
            reasons = hold_reasons(change, entry, None)
            status = "held: " + "; ".join(reasons) if reasons else "accepted"
            endpoints = ", ".join(f"{e.method or '*'} {e.path}" for e in change.endpoints[:4])
            more = f" (+{len(change.endpoints) - 4})" if len(change.endpoints) > 4 else ""
            print(f"   {change.change_type} conf={change.confidence:.2f} [{status}] {change.summary}")
            print(f"     endpoints: {endpoints or '-'}{more}  field: {change.field}  date: {change.effective_date}")
        latency = f"{result.call.latency_ms} ms" if result.call.latency_ms is not None else "cached"
        print(f"   ({latency})")
    print(f"{len(entries)} entries")
    return 0


if __name__ == "__main__":
    sys.exit(main())
