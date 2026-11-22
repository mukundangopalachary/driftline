"""Settings from environment variables, with the repo's git-ignored .env as a fallback (like the API)."""

from pathlib import Path

from pydantic import SecretStr
from pydantic_settings import BaseSettings, SettingsConfigDict

REPO_ROOT = Path(__file__).resolve().parents[3]


class Settings(BaseSettings):
    model_config = SettingsConfigDict(
        env_file=REPO_ROOT / ".env", env_file_encoding="utf-8", extra="ignore", case_sensitive=False
    )

    postgres_host: str = "localhost"
    postgres_port: int = 5432
    postgres_db: str = "driftline"
    # The collector's own role, limited to the tables it needs (docs/design/collector-schema.md).
    collector_db_user: str = "driftline_collector"
    collector_db_password: SecretStr = SecretStr("")

    sources_file: Path = Path(__file__).resolve().parents[2] / "sources.yml"
    # How often the loop asks Postgres which sources are due.
    loop_interval_seconds: int = 60
    http_timeout_seconds: float = 60.0
    # Refuse bodies larger than this. The biggest spec today is about 14 MB.
    max_body_bytes: int = 50 * 1024 * 1024

    def conninfo(self) -> str:
        from psycopg.conninfo import make_conninfo

        return make_conninfo(
            host=self.postgres_host,
            port=self.postgres_port,
            dbname=self.postgres_db,
            user=self.collector_db_user,
            password=self.collector_db_password.get_secret_value(),
            application_name="driftline-collector",
        )
