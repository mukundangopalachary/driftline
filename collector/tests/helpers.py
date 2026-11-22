from datetime import timedelta

from driftline_collector.registry import Registry, SourceDef

SPEC_URL = "https://specs.example.test/openapi.json"


def source(
    source_id: str = "stripe-latest", url: str = SPEC_URL, interval_hours: int = 6, **extra: object
) -> SourceDef:
    return SourceDef.model_validate(
        {
            "id": source_id,
            "kind": "openapi_spec",
            "url": url,
            "format": "json",
            "poll_interval": timedelta(hours=interval_hours),
            **extra,
        }
    )


def registry(*entries: tuple[str, SourceDef]) -> Registry:
    vendors: dict[str, list[SourceDef]] = {}
    for vendor, src in entries:
        vendors.setdefault(vendor, []).append(src)
    return Registry.model_validate({"version": 1, "vendors": [{"vendor": v, "sources": s} for v, s in vendors.items()]})
