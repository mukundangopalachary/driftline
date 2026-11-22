"""Command line: `python -m driftline_collector {sync,run-once,run,diff}`."""

import argparse
import collections
import json
import logging
import signal
import sys
import threading
from pathlib import Path

import httpx
import psycopg

from .config import Settings
from .registry import load_registry
from .runner import run_forever, run_once
from .specdiff import diff_specs
from .sync import sync_sources


def main(argv: list[str] | None = None) -> int:
    parser = argparse.ArgumentParser(prog="driftline-collector")
    sub = parser.add_subparsers(dest="command", required=True)
    sub.add_parser("sync", help="mirror sources.yml into the sources table")
    once = sub.add_parser("run-once", help="sync, then check every due source once")
    once.add_argument("--all", action="store_true", help="check every source, due or not")
    sub.add_parser("run", help="sync, then keep checking sources as they fall due")
    diff = sub.add_parser("diff", help="compare two local OpenAPI JSON files and print the changes (no database)")
    diff.add_argument("old", type=Path)
    diff.add_argument("new", type=Path)
    args = parser.parse_args(argv)

    if args.command == "diff":
        return _diff(args.old, args.new)

    logging.basicConfig(level=logging.INFO, format="%(asctime)s %(levelname)s %(name)s: %(message)s")
    settings = Settings()
    registry = load_registry(settings.sources_file)

    with (
        psycopg.connect(settings.conninfo(), autocommit=True) as conn,
        httpx.Client(timeout=settings.http_timeout_seconds) as client,
    ):
        sync_sources(conn, registry)
        if args.command == "run-once":
            for outcome in run_once(conn, client, registry, settings, force=args.all):
                detail = f" ({outcome.error})" if outcome.error else ""
                if outcome.result == "changed":
                    detail = f" ({outcome.changes} changes stored)"
                print(f"{outcome.source_key}: {outcome.result}{detail}")
        elif args.command == "run":
            stop = threading.Event()
            for sig in (signal.SIGINT, signal.SIGTERM):
                signal.signal(sig, lambda *_: stop.set())
            run_forever(conn, client, registry, settings, stop)
    return 0


def _diff(old: Path, new: Path) -> int:
    changes = diff_specs(json.loads(old.read_bytes()), json.loads(new.read_bytes()))
    for change in changes:
        print(f"{change.change_type:<11} {change.summary}")
    counts = collections.Counter(change.change_type for change in changes)
    print(f"{len(changes)} changes: " + ", ".join(f"{n} {kind}" for kind, n in counts.most_common()))
    return 0


if __name__ == "__main__":
    sys.exit(main())
