"""Command line: `python -m driftline_collector {sync,run-once,run}`."""

import argparse
import logging
import signal
import sys
import threading

import httpx
import psycopg

from .config import Settings
from .registry import load_registry
from .runner import run_forever, run_once
from .sync import sync_sources


def main(argv: list[str] | None = None) -> int:
    parser = argparse.ArgumentParser(prog="driftline-collector")
    sub = parser.add_subparsers(dest="command", required=True)
    sub.add_parser("sync", help="mirror sources.yml into the sources table")
    once = sub.add_parser("run-once", help="sync, then check every due source once")
    once.add_argument("--all", action="store_true", help="check every source, due or not")
    sub.add_parser("run", help="sync, then keep checking sources as they fall due")
    args = parser.parse_args(argv)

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
                print(f"{outcome.source_key}: {outcome.result}" + (f" ({outcome.error})" if outcome.error else ""))
        elif args.command == "run":
            stop = threading.Event()
            for sig in (signal.SIGINT, signal.SIGTERM):
                signal.signal(sig, lambda *_: stop.set())
            run_forever(conn, client, registry, settings, stop)
    return 0


if __name__ == "__main__":
    sys.exit(main())
