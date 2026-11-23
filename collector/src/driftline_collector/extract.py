"""LLM extraction for changelog entries (docs/decisions/0021).

For each new changelog entry the model returns structured changes. Each change is accepted automatically only if
its confidence is at least 0.80 (0.90 for breaking) and all checks pass:

1. the quote appears word for word in the entry (so also in the snapshot), ignoring whitespace and `*` emphasis;
2. the required fields are present and valid (enforced by the output model);
3. when the vendor has a spec, every named endpoint exists in it.

Anything else is stored as `pending_review` with the reasons in `review_note`, for the review command. Nothing is
dropped: an entry the model could not handle becomes one held placeholder carrying the entry text. Severity is
set by code (severity.py), never by the model. One row per endpoint change (0022).
"""

import gzip
import hashlib
import json
import logging
import re
from dataclasses import dataclass, field
from datetime import date, datetime
from typing import Any, Literal
from uuid import UUID

import psycopg
from pydantic import BaseModel, ConfigDict, Field, ValidationError, field_validator

from .changelog import Entry, normalise
from .llm import LlmClient, ResponseCache, cache_key
from .severity import severity

log = logging.getLogger(__name__)

# v2: adds `models` (decisions/0029). A new version gives new cache keys, so v1 answers are not reused.
PROMPT_VERSION = "changelog-v2"
ACCEPT_AT = 0.80
ACCEPT_BREAKING_AT = 0.90
_PATH_PARAM = re.compile(r"\{[^}]*\}")

SYSTEM = """You extract API changes from one entry of a vendor's API changelog. Answer only with JSON matching the
schema.

Rules:
- One item in `changes` per distinct change the entry describes. Most entries describe one. Never return an empty
  list: if the entry is not an API change, return one item with change_type "docs_only" and low confidence.
- change_type:
  - "breaking": existing client code can stop working (endpoint, field, parameter or value removed or renamed,
    type or behaviour changed, new required input).
  - "deprecation": still works today, but removal or end of support is announced.
  - "additive": new capability; existing code keeps working.
  - "docs_only": documentation or clarification only, no behaviour change.
- quote: copy, word for word, the sentence or phrase of the entry that states the change. Do not paraphrase or
  shorten inside the quote.
- summary: one plain sentence, at most 200 characters.
- endpoints: every endpoint the entry names, with the HTTP method in upper case and the path exactly as written,
  for example {"method": "GET", "path": "/repos/{owner}/{repo}"}. Empty when the entry names none. Never add
  endpoints the entry does not name.
- field: the field, property or parameter the change is about, or null.
- effective_date: the date the entry gives for the change or removal, as YYYY-MM-DD, or null. Never guess a date.
- api_version: the API version the entry belongs to, from its heading or text, or null.
- models: every model name the change is about, exactly as written (for example "gemini-2.0-flash"), or an empty
  list. Shutdowns and deprecations of models must list each model.
- confidence: from 0 to 1, how sure you are that change_type and the other fields are right."""

OUTPUT_SCHEMA: dict[str, Any] = {
    "type": "object",
    "properties": {
        "changes": {
            "type": "array",
            "items": {
                "type": "object",
                "properties": {
                    "change_type": {"type": "string", "enum": ["breaking", "deprecation", "additive", "docs_only"]},
                    "summary": {"type": "string"},
                    "quote": {"type": "string"},
                    "endpoints": {
                        "type": "array",
                        "items": {
                            "type": "object",
                            "properties": {
                                "method": {
                                    "type": ["string", "null"],
                                    "enum": ["GET", "POST", "PUT", "PATCH", "DELETE", "HEAD", "OPTIONS", None],
                                },
                                "path": {"type": "string"},
                            },
                            "required": ["method", "path"],
                        },
                    },
                    "field": {"type": ["string", "null"]},
                    "effective_date": {"type": ["string", "null"], "format": "date"},
                    "api_version": {"type": ["string", "null"]},
                    "models": {"type": "array", "items": {"type": "string"}},
                    "confidence": {"type": "number", "minimum": 0, "maximum": 1},
                },
                "required": [
                    "change_type",
                    "summary",
                    "quote",
                    "endpoints",
                    "field",
                    "effective_date",
                    "api_version",
                    "models",
                    "confidence",
                ],
            },
        }
    },
    "required": ["changes"],
}


class ExtractedEndpoint(BaseModel):
    model_config = ConfigDict(extra="ignore")
    method: Literal["GET", "POST", "PUT", "PATCH", "DELETE", "HEAD", "OPTIONS"] | None = None
    path: str = Field(min_length=1, pattern=r"^/")


class ExtractedChange(BaseModel):
    model_config = ConfigDict(extra="ignore")
    change_type: Literal["breaking", "deprecation", "additive", "docs_only"]
    summary: str = Field(min_length=1)
    quote: str = Field(min_length=1)
    endpoints: list[ExtractedEndpoint] = []
    field: str | None = None
    effective_date: date | None = None
    api_version: str | None = None
    models: list[str] = []
    confidence: float = Field(ge=0, le=1)

    @field_validator("summary", "quote")
    @classmethod
    def _not_blank(cls, value: str) -> str:
        if not value.strip():
            raise ValueError("must not be blank")
        return value


class Extraction(BaseModel):
    model_config = ConfigDict(extra="ignore")
    changes: list[ExtractedChange] = Field(min_length=1)


@dataclass
class Call:
    """One model answer, from the model or the cache. Becomes an llm_extractions row."""

    input_sha256: str
    model_id: str
    prompt_version: str
    settings: dict[str, Any]
    raw_text: str
    input_tokens: int | None = None
    output_tokens: int | None = None
    latency_ms: int | None = None
    cached: bool = False


@dataclass
class EntryResult:
    entry: Entry
    call: Call
    changes: list[ExtractedChange] = field(default_factory=list)
    problem: str | None = None  # why the answer could not be used; the entry is then held as a placeholder


def build_prompt(vendor: str, entry: Entry) -> str:
    return f"Vendor: {vendor}\nSection heading: {entry.heading or '(none)'}\n\nChangelog entry:\n{entry.text}\n"


def parse_answer(text: str) -> tuple[list[ExtractedChange], str | None]:
    try:
        return Extraction.model_validate_json(text).changes, None
    except ValidationError as exc:
        return [], f"model output did not validate: {exc.error_count()} errors, first: {exc.errors()[0]['msg']}"


class Extractor:
    def __init__(self, client: LlmClient, cache: ResponseCache) -> None:
        self.client = client
        self.cache = cache

    def extract(self, vendor: str, entry: Entry) -> EntryResult:
        """Ask the model about one entry, or reuse a cached answer. Raises LlmError when the call fails."""
        prompt = build_prompt(vendor, entry)
        key = cache_key(self.client.model_id, PROMPT_VERSION, self.client.settings, SYSTEM + "\n" + prompt)
        input_sha = key.removeprefix("llm:v1:")
        cached = self.cache.get(key)
        if cached is not None and isinstance(cached.get("text"), str):
            call = Call(
                input_sha, self.client.model_id, PROMPT_VERSION, self.client.settings, cached["text"], cached=True
            )
        else:
            response = self.client.generate_json(SYSTEM, prompt, OUTPUT_SCHEMA)
            call = Call(
                input_sha,
                self.client.model_id,
                PROMPT_VERSION,
                self.client.settings,
                response.text,
                response.input_tokens,
                response.output_tokens,
                response.latency_ms,
            )
        changes, problem = parse_answer(call.raw_text)
        if problem is None and not call.cached:
            self.cache.put(key, {"text": call.raw_text})  # only usable answers are cached
        return EntryResult(entry, call, changes, problem)


# ---- checks and status ------------------------------------------------------------------------------------------


def _loose(text: str) -> str:
    return normalise(text.replace("*", ""))


def known_endpoints(conn: psycopg.Connection, vendor_id: UUID) -> set[tuple[str, str]] | None:
    """(METHOD, normalised path) from the newest snapshot of each of the vendor's specs. None if it has no spec."""
    rows = conn.execute(
        """
        select distinct on (s.id) ss.content_gzip
        from sources s join source_snapshots ss on ss.source_id = s.id
        where s.vendor_id = %s and s.kind = 'openapi_spec' and s.active and ss.content_gzip is not null
        order by s.id, ss.fetched_at desc
        """,
        (vendor_id,),
    ).fetchall()
    if not rows:
        return None
    found: set[tuple[str, str]] = set()
    for (content,) in rows:
        try:
            document = json.loads(gzip.decompress(content))
        except ValueError:
            continue  # YAML specs are not used by any source today
        for path, item in (document.get("paths") or {}).items():
            if isinstance(item, dict):
                for method in item:
                    found.add((method.upper(), _PATH_PARAM.sub("{}", path)))
    return found


def hold_reasons(change: ExtractedChange, entry: Entry, endpoints: set[tuple[str, str]] | None) -> list[str]:
    reasons = []
    threshold = ACCEPT_BREAKING_AT if change.change_type == "breaking" else ACCEPT_AT
    if change.confidence < threshold:
        reasons.append(f"confidence {change.confidence:.2f} below {threshold:.2f}")
    if _loose(change.quote) not in _loose(entry.text):
        reasons.append("quote not found word for word in the entry")
    if endpoints is not None:
        paths = {p for _, p in endpoints}
        missing = [
            f"{e.method or '*'} {e.path}"
            for e in change.endpoints
            if (e.method and (e.method, _PATH_PARAM.sub("{}", e.path)) not in endpoints)
            or (not e.method and _PATH_PARAM.sub("{}", e.path) not in paths)
        ]
        if missing:
            reasons.append("endpoint not in the vendor's spec: " + ", ".join(missing[:5]))
    return reasons


# ---- storage ----------------------------------------------------------------------------------------------------


@dataclass(frozen=True)
class ChangelogTarget:
    source_id: UUID
    vendor_id: UUID
    source_url: str
    api_version: str | None
    snapshot_id: UUID


def _extraction_id(conn: psycopg.Connection, snapshot_id: UUID, call: Call, parsed_ok: bool, error: str | None) -> UUID:
    """One row per model answer. A cached answer reuses the row of the call that produced it, when there is one."""
    if call.cached:
        row = conn.execute(
            """
            select id from llm_extractions where input_sha256 = %s and model_id = %s and prompt_version = %s
            order by created_at desc limit 1
            """,
            (call.input_sha256, call.model_id, call.prompt_version),
        ).fetchone()
        if row is not None:
            return UUID(str(row[0]))
    try:
        raw: Any = json.loads(call.raw_text)
    except ValueError:
        raw = {"unparsed_text": call.raw_text[:100_000]}
    row = conn.execute(
        """
        insert into llm_extractions (snapshot_id, input_sha256, model_id, prompt_version, settings, raw_response,
            parsed_ok, error, input_tokens, output_tokens, latency_ms)
        values (%s, %s, %s, %s, %s, %s, %s, %s, %s, %s, %s)
        returning id
        """,
        (
            snapshot_id,
            call.input_sha256,
            call.model_id,
            call.prompt_version,
            json.dumps(call.settings),
            json.dumps(raw),
            parsed_ok,
            error,
            call.input_tokens,
            call.output_tokens,
            call.latency_ms,
        ),
    ).fetchone()
    assert row is not None
    return UUID(str(row[0]))


def _dedup(target: ChangelogTarget, entry: Entry, *parts: str | None) -> str:
    material = [str(target.vendor_id), str(target.source_id), entry.key, *[p or "" for p in parts]]
    return hashlib.sha256("\x1f".join(material).encode()).hexdigest()


def store_entry_results(
    conn: psycopg.Connection,
    target: ChangelogTarget,
    results: list[EntryResult],
    endpoints: set[tuple[str, str]] | None,
    detected_at: datetime,
) -> tuple[int, int]:
    """Store the changes. Returns (accepted, held) counts of new rows. Call inside the caller's transaction.

    The dedup key is built from the entry, not the snapshot pair, so an entry seen again later is not stored twice.
    """
    today = detected_at.date()
    accepted = held = 0
    for result in results:
        extraction_id = _extraction_id(conn, target.snapshot_id, result.call, result.problem is None, result.problem)
        rows: list[tuple[ExtractedChange | None, ExtractedEndpoint | None, list[str]]] = []
        if result.problem is not None:
            rows.append((None, None, [result.problem]))
        for change in result.changes:
            reasons = hold_reasons(change, result.entry, endpoints)
            targets: list[ExtractedEndpoint | None] = list(change.endpoints) or [None]
            for endpoint_of in targets:
                rows.append((change, endpoint_of, reasons))

        for maybe_change, endpoint, reasons in rows:
            values: tuple[str, str, str, date | None, str | None, float]
            if maybe_change is None:
                values = (
                    "docs_only",
                    f"Could not extract this changelog entry automatically ({result.entry.heading})",
                    result.entry.text,
                    None,
                    target.api_version,
                    0.0,
                )
                key = _dedup(target, result.entry, "placeholder")
            else:
                values = (
                    maybe_change.change_type,
                    maybe_change.summary[:2000],
                    maybe_change.quote,
                    maybe_change.effective_date,
                    maybe_change.api_version or target.api_version,
                    round(maybe_change.confidence, 2),
                )
                key = _dedup(
                    target,
                    result.entry,
                    maybe_change.change_type,
                    _loose(maybe_change.quote),
                    maybe_change.field,
                    endpoint.method if endpoint else None,
                    endpoint.path if endpoint else None,
                )
            change_type, summary, quote, effective, api_version, confidence = values
            status = "pending_review" if reasons else "accepted"
            row = conn.execute(
                """
                insert into api_changes (vendor_id, source_id, from_snapshot_id, to_snapshot_id, llm_extraction_id,
                    api_version, change_type, severity, summary, effective_date, source_url, source_quote,
                    classifier, confidence, status, review_note, dedup_key, detected_at, models)
                values (%s, %s, null, %s, %s, %s, %s, %s, %s, %s, %s, %s, 'llm', %s, %s, %s, %s, %s, %s)
                on conflict (dedup_key) do nothing
                returning id
                """,
                (
                    target.vendor_id,
                    target.source_id,
                    target.snapshot_id,
                    extraction_id,
                    api_version,
                    change_type,
                    severity(str(change_type), effective, today),
                    summary,
                    effective,
                    target.source_url,
                    quote,
                    confidence,
                    status,
                    ("held: " + "; ".join(reasons)) if reasons else None,
                    key,
                    detected_at,
                    _models(maybe_change),
                ),
            ).fetchone()
            if row is None:
                continue
            if endpoint is not None:
                conn.execute(
                    "insert into api_change_endpoints (api_change_id, http_method, path, field)"
                    " values (%s, %s, %s, %s)",
                    (row[0], endpoint.method, endpoint.path, maybe_change.field if maybe_change else None),
                )
            if reasons:
                held += 1
            else:
                accepted += 1
    return accepted, held


def _models(change: ExtractedChange | None) -> list[str] | None:
    """Model names the change is about (decisions/0029), cleaned and without duplicates. None when there are none."""
    if change is None:
        return None
    names = []
    for name in change.models:
        cleaned = name.strip().removeprefix("models/")
        if cleaned and cleaned not in names and len(cleaned) <= 200:
            names.append(cleaned)
    return names or None
