"""Load and validate collector/sources.yml (docs/decisions/0020). A mistake in the file fails at startup."""

import re
from datetime import timedelta
from pathlib import Path
from typing import Literal

import yaml
from pydantic import BaseModel, ConfigDict, Field, field_validator, model_validator

SourceKind = Literal["openapi_spec", "changelog_markdown", "changelog_html", "rss"]
SourceFormat = Literal["json", "yaml", "discovery", "markdown", "html", "xml"]

_INTERVAL = re.compile(r"^(\d+)([mhd])$")
_UNITS = {"m": "minutes", "h": "hours", "d": "days"}


def parse_interval(value: str) -> timedelta:
    """'15m', '6h' or '1d'. At least 5 minutes, to stay polite to vendors."""
    match = _INTERVAL.match(value)
    if not match:
        raise ValueError(f"poll_interval must look like 15m, 6h or 1d, got {value!r}")
    interval = timedelta(**{_UNITS[match.group(2)]: int(match.group(1))})
    if interval < timedelta(minutes=5):
        raise ValueError(f"poll_interval must be at least 5m, got {value!r}")
    return interval


class SourceDef(BaseModel):
    model_config = ConfigDict(extra="forbid", frozen=True)

    id: str = Field(pattern=r"^[a-z0-9][a-z0-9-]*$", max_length=100)
    kind: SourceKind
    url: str = Field(pattern=r"^https://")
    format: SourceFormat
    api_version: str | None = None
    poll_interval: timedelta

    @field_validator("poll_interval", mode="before")
    @classmethod
    def _interval(cls, value: object) -> object:
        return parse_interval(value) if isinstance(value, str) else value

    @model_validator(mode="after")
    def _kind_matches_format(self) -> SourceDef:
        if self.kind == "openapi_spec" and self.format not in ("json", "yaml", "discovery"):
            raise ValueError(f"{self.id}: an openapi_spec must be json, yaml or discovery (Google Discovery JSON)")
        return self


class VendorSources(BaseModel):
    model_config = ConfigDict(extra="forbid", frozen=True)

    vendor: str = Field(pattern=r"^[a-z0-9][a-z0-9-]*$")
    sources: list[SourceDef] = Field(min_length=1)


class Registry(BaseModel):
    model_config = ConfigDict(extra="forbid", frozen=True)

    version: Literal[1]
    vendors: list[VendorSources]

    @model_validator(mode="after")
    def _unique(self) -> Registry:
        slugs = [v.vendor for v in self.vendors]
        if len(slugs) != len(set(slugs)):
            raise ValueError("a vendor is listed twice")
        ids = [s.id for v in self.vendors for s in v.sources]
        dupes = sorted({i for i in ids if ids.count(i) > 1})
        if dupes:
            raise ValueError(f"source ids must be unique, repeated: {', '.join(dupes)}")
        return self

    def all_sources(self) -> list[tuple[str, SourceDef]]:
        """(vendor slug, source) pairs."""
        return [(v.vendor, s) for v in self.vendors for s in v.sources]


def load_registry(path: Path) -> Registry:
    with path.open(encoding="utf-8") as handle:
        data = yaml.safe_load(handle)
    return Registry.model_validate(data)
