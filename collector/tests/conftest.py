"""Real Postgres for the tests, built from the API's own migration files (docs/decisions/0019, 0023).

The tests connect as the collector's role, so they also check that its grants are enough and no more.
"""

import re
from collections.abc import Iterator
from dataclasses import dataclass
from pathlib import Path

import psycopg
import pytest
from psycopg import sql
from psycopg.conninfo import make_conninfo
from testcontainers.community.postgres import PostgresContainer

MIGRATIONS = Path(__file__).resolve().parents[2] / "api" / "src" / "main" / "resources" / "db" / "migration"
COLLECTOR_ROLE = "driftline_collector"
COLLECTOR_PASSWORD = "collector-test-password"
COLLECTOR_TABLES = "api_change_endpoints, api_changes, llm_extractions, source_snapshots, sources"


@dataclass(frozen=True)
class Database:
    host: str
    port: int
    dbname: str
    admin_user: str
    admin_password: str

    def conninfo(self, user: str, password: str) -> str:
        return make_conninfo(host=self.host, port=self.port, dbname=self.dbname, user=user, password=password)

    def admin_conninfo(self) -> str:
        return self.conninfo(self.admin_user, self.admin_password)


def migration_files() -> list[Path]:
    def version(path: Path) -> int:
        match = re.match(r"V(\d+)__", path.name)
        assert match, f"unexpected migration name {path.name}"
        return int(match.group(1))

    return sorted(MIGRATIONS.glob("V*__*.sql"), key=version)


@pytest.fixture(scope="session")
def database() -> Iterator[Database]:
    with PostgresContainer("postgres:16", driver=None) as container:
        db = Database(
            host=container.get_container_host_ip(),
            port=int(container.get_exposed_port(5432)),
            dbname=container.dbname,
            admin_user=container.username,
            admin_password=container.password,
        )
        with psycopg.connect(db.admin_conninfo(), autocommit=True) as admin:
            # The role exists before the migrations run, so V5's grant block applies, as in production.
            admin.execute(
                sql.SQL("create role {} login password {}").format(
                    sql.Identifier(COLLECTOR_ROLE), sql.Literal(COLLECTOR_PASSWORD)
                )
            )
            for path in migration_files():
                admin.execute(path.read_text(encoding="utf-8"))
        yield db


@pytest.fixture
def admin(database: Database) -> Iterator[psycopg.Connection]:
    with psycopg.connect(database.admin_conninfo(), autocommit=True) as conn:
        yield conn


@pytest.fixture
def conn(database: Database, admin: psycopg.Connection) -> Iterator[psycopg.Connection]:
    """A connection as the collector role, on clean collector tables."""
    admin.execute(f"truncate {COLLECTOR_TABLES} restart identity cascade")
    with psycopg.connect(database.conninfo(COLLECTOR_ROLE, COLLECTOR_PASSWORD), autocommit=True) as connection:
        yield connection
