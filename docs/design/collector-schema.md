# Collector tables (draft)

> Status: accepted by the owner 2026-11-22, written as migration `api/src/main/resources/db/migration/V5__collector_tables.sql`. Originally a sketch by Claude. It becomes a Flyway migration in `api/` once the owner accepts it (the `api` service owns the schema, `decisions/0013` rule 9, `0019`). Follows the conventions in `0013`.

## How the pieces fit

```
collector/sources.yml  --(collector syncs on start)-->  sources
                                                          |
                         each fetch that found new content v
                                                     source_snapshots
                                                          |
             spec diff (code)  or  changelog text -> LLM  |
                                    |                     |
                                    v                     v
                              llm_extractions -----> api_changes ----> api_change_endpoints
                              (raw model output)     (the change record,   (one row per
                                                      status, review)       affected endpoint)
```

Java reads `api_changes` and `api_change_endpoints` in Stage 3 and joins them with `declared_usage`. Only rows with `status = 'accepted'` produce alerts.

## Tables

### `sources`: one row per entry in `sources.yml`, plus its runtime state

The YAML defines the source. On start the collector upserts a row per YAML `id`, so state survives restarts and the row can be joined. A source removed from the YAML is marked inactive, not deleted, so its history stays.

```sql
create table sources (
    id                    uuid        not null default gen_random_uuid(),
    source_key            text        not null,  -- the `id` in sources.yml
    vendor_id             uuid        not null,
    kind                  text        not null,
    url                   text        not null,
    api_version           text,                  -- null when one file covers all versions
    active                boolean     not null default true,
    -- runtime state
    etag                  text,
    last_content_sha256   text,
    last_checked_at       timestamptz,
    last_changed_at       timestamptz,
    last_success_at       timestamptz,
    consecutive_failures  integer     not null default 0,
    last_error            text,
    health                text        not null default 'ok',
    created_at            timestamptz not null default now(),
    updated_at            timestamptz not null default now(),
    constraint pk_sources primary key (id),
    constraint uq_sources_source_key unique (source_key),
    constraint fk_sources_vendor foreign key (vendor_id) references vendors (id) on delete restrict,
    constraint ck_sources_kind check (kind in ('openapi_spec', 'changelog_markdown', 'changelog_html', 'rss')),
    constraint ck_sources_health check (health in ('ok', 'failing', 'broken')),
    constraint ck_sources_failures check (consecutive_failures >= 0)
);
create index ix_sources_vendor_id on sources (vendor_id);
```

`health` makes source breakage visible instead of silent (a Stage 2 exit criterion): `failing` after one failed fetch, `broken` after several in a row or when the content no longer parses. The thresholds are open.

### `source_snapshots`: each version of a source the collector fetched

A row is written only when the content changed (new ETag and new hash). The diff needs the previous version, so the content is kept, compressed.

```sql
create table source_snapshots (
    id              uuid        not null default gen_random_uuid(),
    source_id       uuid        not null,
    fetched_at      timestamptz not null,
    content_sha256  text        not null,
    etag            text,
    size_bytes      bigint      not null,
    content_gzip    bytea       not null,
    created_at      timestamptz not null default now(),
    constraint pk_source_snapshots primary key (id),
    constraint fk_source_snapshots_source foreign key (source_id) references sources (id) on delete restrict,
    constraint uq_source_snapshots_source_hash unique (source_id, content_sha256),
    constraint ck_source_snapshots_size check (size_bytes >= 0)
);
create index ix_source_snapshots_source_id on source_snapshots (source_id, fetched_at desc);
```

Size matters: specs are 5 to 14 MB raw (`research/vendor-sources.md`). OpenAI's spec changes several times a day, so keeping every version adds up. JSON compresses well, but a retention rule is needed (open).

### `llm_extractions`: what the model was asked and what it returned

Answers "where is the LLM output stored" (`0021`). One row per model call that was actually made (cache hits do not add a row). The Redis cache key (`0021`) is built from the same inputs.

```sql
create table llm_extractions (
    id               uuid        not null default gen_random_uuid(),
    snapshot_id      uuid        not null,
    input_sha256     text        not null,
    model_id         text        not null,
    prompt_version   text        not null,
    settings         jsonb       not null,       -- temperature and the like
    raw_response     jsonb,                      -- the model's output, verbatim
    parsed_ok        boolean     not null,
    error            text,
    input_tokens     integer,
    output_tokens    integer,
    latency_ms       integer,
    created_at       timestamptz not null default now(),
    constraint pk_llm_extractions primary key (id),
    constraint fk_llm_extractions_snapshot foreign key (snapshot_id) references source_snapshots (id) on delete restrict
);
create index ix_llm_extractions_snapshot_id on llm_extractions (snapshot_id);
```

### `api_changes`: the change record

One row per detected change, from a spec diff or from the LLM. This is the table Java reads.

```sql
create table api_changes (
    id                  uuid        not null default gen_random_uuid(),
    vendor_id           uuid        not null,
    source_id           uuid        not null,
    from_snapshot_id    uuid,                    -- null for changelog entries
    to_snapshot_id      uuid        not null,
    llm_extraction_id   uuid,                    -- set when classifier = 'llm'
    api_version         text,                    -- null when not version specific or unknown
    change_type         text        not null,
    severity            text        not null,
    summary             text        not null,
    effective_date      date,                    -- deprecation or sunset date when known
    source_url          text        not null,    -- 0013 rule 10
    source_quote        text        not null,    -- 0013 rule 10
    quote_truncated     boolean     not null default false,
    classifier          text        not null,
    confidence          numeric(3,2),            -- LLM only
    status              text        not null,
    review_note         text,
    reviewed_at         timestamptz,
    dedup_key           text        not null,
    detected_at         timestamptz not null,
    created_at          timestamptz not null default now(),
    updated_at          timestamptz not null default now(),
    constraint pk_api_changes primary key (id),
    constraint uq_api_changes_dedup_key unique (dedup_key),
    constraint fk_api_changes_vendor foreign key (vendor_id) references vendors (id) on delete restrict,
    constraint fk_api_changes_source foreign key (source_id) references sources (id) on delete restrict,
    constraint fk_api_changes_from_snapshot foreign key (from_snapshot_id) references source_snapshots (id) on delete restrict,
    constraint fk_api_changes_to_snapshot foreign key (to_snapshot_id) references source_snapshots (id) on delete restrict,
    constraint fk_api_changes_llm_extraction foreign key (llm_extraction_id) references llm_extractions (id) on delete restrict,
    constraint ck_api_changes_change_type check (change_type in ('breaking', 'deprecation', 'additive', 'docs_only')),
    constraint ck_api_changes_severity check (severity in ('high', 'medium', 'low')),
    constraint ck_api_changes_classifier check (classifier in ('spec_diff', 'llm')),
    constraint ck_api_changes_status check (status in ('accepted', 'pending_review', 'rejected')),
    constraint ck_api_changes_confidence check (confidence is null or confidence between 0 and 1),
    constraint ck_api_changes_llm_fields check (
        (classifier = 'llm' and llm_extraction_id is not null and confidence is not null)
        or (classifier = 'spec_diff' and llm_extraction_id is null)),
    constraint ck_api_changes_quote check (length(btrim(source_quote)) > 0)
);
create index ix_api_changes_vendor_id on api_changes (vendor_id, detected_at desc);
create index ix_api_changes_source_id on api_changes (source_id);
create index ix_api_changes_from_snapshot_id on api_changes (from_snapshot_id);
create index ix_api_changes_to_snapshot_id on api_changes (to_snapshot_id);
create index ix_api_changes_llm_extraction_id on api_changes (llm_extraction_id);
create index ix_api_changes_pending on api_changes (detected_at) where status = 'pending_review';
```

- `status`: spec-diff changes start `accepted`. LLM changes start `accepted` only if they pass the threshold and checks in `0021`, otherwise `pending_review`. The review command (`0021`) sets `rejected` or `accepted` and fills `review_note` and `reviewed_at`.
- `dedup_key`: a hash of vendor, source, the snapshot pair and the change signature (type plus affected endpoints). The collector inserts with "on conflict do nothing", so re-runs never duplicate (`0019`).
- `source_quote` for a spec diff is the changed fragment of the spec. For a changelog it is the entry text. The LLM check in `0021` requires the quote to appear word for word in the snapshot.

### `api_change_endpoints`: which endpoints a change touches

A child table rather than a JSON column, because Stage 3 matches on it and Stage 4 matches on path.

```sql
create table api_change_endpoints (
    id             uuid        not null default gen_random_uuid(),
    api_change_id  uuid        not null,
    http_method    text,                         -- null when the change is not tied to one method
    path           text        not null,         -- as written in the spec, e.g. /v1/customers/{customer}
    field          text,                         -- e.g. response.rate, when the change is one field
    created_at     timestamptz not null default now(),
    constraint pk_api_change_endpoints primary key (id),
    constraint fk_api_change_endpoints_change foreign key (api_change_id) references api_changes (id) on delete cascade,
    constraint ck_api_change_endpoints_method check (
        http_method is null or http_method in ('GET', 'POST', 'PUT', 'PATCH', 'DELETE', 'HEAD', 'OPTIONS'))
);
create index ix_api_change_endpoints_api_change_id on api_change_endpoints (api_change_id);
create index ix_api_change_endpoints_path on api_change_endpoints (path);
```

## Who writes what

| Table | Collector (Python) | API (Java) |
|---|---|---|
| `vendors` | read | read (written by migrations) |
| `sources`, `source_snapshots`, `llm_extractions` | read and write | read, if ever needed |
| `api_changes`, `api_change_endpoints` | read and write (including review) | read |

The collector gets its own Postgres role with exactly these grants (`0019`). Set up in the migration that creates the tables, or separately (open).

## Answered by the owner (2026-11-22)

- **Severity meanings:**
  - `high`: needs fixing quickly.
  - `medium`: fix within a set time, or before the next update. Example: something is deprecated now and its removal in a later version would become `high`.
  - `low`: there is plenty of time, or it is only a warning.
  The time windows for `medium` and `low` are not set yet.
- **Quote cap:** spec-diff quotes are capped at **1000 characters**, with `quote_truncated` set when cut. The full content stays in the snapshots, so nothing is lost. Changelog quotes are not cut, because the LLM check needs the exact text (`0021`).
- **Collector role:** **not** created by a Flyway migration. Claude's note on why that is fine: a migration would have to carry the password, which would then sit in git. Instead the role is created outside Flyway (in dev, a Postgres init script that reads the password from `.env`; in production, by whoever runs the database, hosting is open). The migration only grants table permissions to the role by name.

## Answered by the owner, later (2026-11-22)

- **Severity time windows:** the deadline comes from the vendor's own deprecation or sunset date (`effective_date`) when there is one. When there is none, use a default of 1 to 2 weeks. Claude's reading, owner to correct: `medium` 1 week, `low` 2 weeks.
- **Snapshot retention: 1 month.** Context from the owner: everything runs on free tiers. Snapshot content older than a month is deleted. Whether the snapshot row (hash, size, date) stays without its content is open.
- **Change granularity:** one record per endpoint change in `api_changes` plus `api_change_endpoints`. Free users see changes grouped by type, premium users per endpoint, both read from the same rows (`0022`).
- **Source health:** `failing` after 1 failed check, `broken` after 3 failed checks in a row, and `broken` at once when the content downloads but no longer parses. The owner is told when a source becomes `broken`.

## Claude's choices (delegated by owner, 2026-11-22)

### Default severity

Severity is set by code from the change type and the vendor's date, not by the LLM. The LLM only extracts the type and the date. The reviewer can override.

| Change | Severity | Deadline |
|---|---|---|
| Breaking, already live or no date given | `high` | now |
| Breaking, vendor date in the future | `medium` | the vendor's date |
| Deprecation (still works, removal announced) | `medium` | the sunset date, else 1 week |
| Additive | `low` | 2 weeks, or just a warning |
| Docs only | `low` | warning |
| Any change whose vendor date is 7 days away or less | `high` | the vendor's date |

The stored `severity` is the value at detection time. A `medium` with a date becomes more urgent as the date nears, so Stage 3 works out the current urgency from `severity` and `effective_date` instead of trusting the stored value forever.

### Snapshot rows after the 1-month retention

- The **row stays, the content goes**: `content_gzip` is set to null and `content_deleted_at` records when. Changes and LLM extractions point at snapshots as evidence, and the row is small (hash, size, dates).
- The **newest snapshot of each source keeps its content** however old it is, because the next diff needs a base. Without this, a source that has not changed for over a month would lose the version the next change is compared against.

## Measured snapshot sizes (gzip, 2026-11-22)

| Spec | Raw | Compressed |
|---|---|---|
| OpenAI `openapi.json` | 5.1 MB | 0.52 MB |
| Stripe `latest/openapi.spec3.json` | 5.2 MB | 0.62 MB |
| GitHub `api.github.com.2026-03-10.json` | 14.2 MB | 1.0 MB |
| Twilio `twilio_api_v2010.json` | 1.9 MB | 0.11 MB |

Rough estimate for the first 3 vendors at the commit rates seen in `research/vendor-sources.md`: about 1 GB a year with every version kept, about 80 to 100 MB for a month. An estimate, not a measurement over time.

## Open

- Nothing left in the table design itself. Collector behaviour (retention job schedule, review command) is built with the collector.
- How spec diffs fill `api_changes`: `design/spec-diff.md`.

