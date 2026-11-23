from datetime import timedelta
from pathlib import Path
from typing import Any

import pytest
import yaml
from pydantic import ValidationError

from driftline_collector.registry import Registry, load_registry, parse_interval

REAL_FILE = Path(__file__).resolve().parents[1] / "sources.yml"


def valid() -> Any:
    return yaml.safe_load(REAL_FILE.read_text(encoding="utf-8"))


def test_the_real_sources_file_loads() -> None:
    registry = load_registry(REAL_FILE)
    assert {v.vendor for v in registry.vendors} == {"github", "stripe", "openai", "gemini"}
    assert all(s.url.startswith("https://") for _, s in registry.all_sources())


@pytest.mark.parametrize(
    ("text", "expected"),
    [("15m", timedelta(minutes=15)), ("6h", timedelta(hours=6)), ("1d", timedelta(days=1))],
)
def test_intervals(text: str, expected: timedelta) -> None:
    assert parse_interval(text) == expected


@pytest.mark.parametrize("text", ["6", "6 hours", "1m", "0h", "-1h"])
def test_bad_or_too_short_intervals_are_rejected(text: str) -> None:
    with pytest.raises(ValueError):
        parse_interval(text)


def mutate(path: str, value: object) -> Any:
    data = valid()
    first = data["vendors"][0]["sources"][0]
    first[path] = value
    return data


@pytest.mark.parametrize(
    ("field", "value"),
    [
        ("url", "http://insecure.example.test/spec.json"),
        ("kind", "carrier_pigeon"),
        ("format", "markdown"),  # an openapi_spec must be json or yaml
        ("id", "Has Spaces"),
        ("surprise", "unknown fields are rejected"),
    ],
)
def test_mistakes_in_a_source_fail_validation(field: str, value: object) -> None:
    with pytest.raises(ValidationError):
        Registry.model_validate(mutate(field, value))


def test_source_ids_must_be_unique() -> None:
    data = valid()
    vendors = data["vendors"]
    vendors[1]["sources"][0]["id"] = vendors[0]["sources"][0]["id"]
    with pytest.raises(ValidationError, match="repeated"):
        Registry.model_validate(data)


def test_a_vendor_cannot_be_listed_twice() -> None:
    data = valid()
    vendors = data["vendors"]
    vendors[1]["vendor"] = vendors[0]["vendor"]
    with pytest.raises(ValidationError, match="twice"):
        Registry.model_validate(data)
