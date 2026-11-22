-- Stage 2 collector tables. The Python collector writes them directly, Java reads (decisions/0019).
-- Design and reasoning: docs/design/collector-schema.md. Conventions: decisions/0013.

-- One row per entry in collector/sources.yml, plus its runtime state. Synced by the collector on start.
create table sources (
    id                    uuid        not null default gen_random_uuid(),
    source_key            text        not null,
    vendor_id             uuid        not null,
    kind                  text        not null,
    url                   text        not null,
    api_version           text,
    active                boolean     not null default true,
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

-- Each new version of a source. Content is kept compressed for 1 month, then set to null while the row stays,
-- so changes keep pointing at their evidence. The newest snapshot of each source keeps its content regardless
-- of age, because the next diff needs it.
create table source_snapshots (
    id                  uuid        not null default gen_random_uuid(),
    source_id           uuid        not null,
    fetched_at          timestamptz not null,
    content_sha256      text        not null,
    etag                text,
    size_bytes          bigint      not null,
    content_gzip        bytea,
    content_deleted_at  timestamptz,
    created_at          timestamptz not null default now(),
    constraint pk_source_snapshots primary key (id),
    constraint fk_source_snapshots_source foreign key (source_id) references sources (id) on delete restrict,
    constraint uq_source_snapshots_source_hash unique (source_id, content_sha256),
    constraint ck_source_snapshots_size check (size_bytes >= 0),
    constraint ck_source_snapshots_content check (
        (content_gzip is not null and content_deleted_at is null)
        or (content_gzip is null and content_deleted_at is not null))
);
create index ix_source_snapshots_source_id on source_snapshots (source_id, fetched_at desc);

-- Every LLM call actually made (cache hits add no row). Where the model's output is stored (decisions/0021).
create table llm_extractions (
    id              uuid        not null default gen_random_uuid(),
    snapshot_id     uuid        not null,
    input_sha256    text        not null,
    model_id        text        not null,
    prompt_version  text        not null,
    settings        jsonb       not null,
    raw_response    jsonb,
    parsed_ok       boolean     not null,
    error           text,
    input_tokens    integer,
    output_tokens   integer,
    latency_ms      integer,
    created_at      timestamptz not null default now(),
    constraint pk_llm_extractions primary key (id),
    constraint fk_llm_extractions_snapshot foreign key (snapshot_id) references source_snapshots (id) on delete restrict
);
create index ix_llm_extractions_snapshot_id on llm_extractions (snapshot_id);

-- One row per endpoint-level change (decisions/0022). Only status = 'accepted' produces alerts.
create table api_changes (
    id                 uuid         not null default gen_random_uuid(),
    vendor_id          uuid         not null,
    source_id          uuid         not null,
    from_snapshot_id   uuid,
    to_snapshot_id     uuid         not null,
    llm_extraction_id  uuid,
    api_version        text,
    change_type        text         not null,
    severity           text         not null,
    summary            text         not null,
    effective_date     date,
    source_url         text         not null,
    source_quote       text         not null,
    quote_truncated    boolean      not null default false,
    classifier         text         not null,
    confidence         numeric(3,2),
    status             text         not null,
    review_note        text,
    reviewed_at        timestamptz,
    dedup_key          text         not null,
    detected_at        timestamptz  not null,
    created_at         timestamptz  not null default now(),
    updated_at         timestamptz  not null default now(),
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
    constraint ck_api_changes_quote check (length(btrim(source_quote)) > 0),
    -- Changelog quotes are never cut (the LLM check needs the exact text). Spec-diff quotes are cut at 1000 characters.
    constraint ck_api_changes_quote_length check (classifier = 'llm' or length(source_quote) <= 1000),
    -- Pending items are not reviewed yet. Only the reviewer rejects. Accepted can be automatic or reviewed.
    constraint ck_api_changes_reviewed check (
        (status = 'pending_review' and reviewed_at is null)
        or (status = 'rejected' and reviewed_at is not null)
        or status = 'accepted')
);
create index ix_api_changes_vendor_id on api_changes (vendor_id, detected_at desc);
create index ix_api_changes_source_id on api_changes (source_id);
create index ix_api_changes_from_snapshot_id on api_changes (from_snapshot_id);
create index ix_api_changes_to_snapshot_id on api_changes (to_snapshot_id);
create index ix_api_changes_llm_extraction_id on api_changes (llm_extraction_id);
create index ix_api_changes_pending on api_changes (detected_at) where status = 'pending_review';

-- Which endpoint (and optionally which field) a change touches. Stage 3 and Stage 4 match on this.
create table api_change_endpoints (
    id             uuid        not null default gen_random_uuid(),
    api_change_id  uuid        not null,
    http_method    text,
    path           text        not null,
    field          text,
    created_at     timestamptz not null default now(),
    constraint pk_api_change_endpoints primary key (id),
    constraint fk_api_change_endpoints_change foreign key (api_change_id) references api_changes (id) on delete cascade,
    constraint ck_api_change_endpoints_method check (
        http_method is null or http_method in ('GET', 'POST', 'PUT', 'PATCH', 'DELETE', 'HEAD', 'OPTIONS'))
);
create index ix_api_change_endpoints_api_change_id on api_change_endpoints (api_change_id);
create index ix_api_change_endpoints_path on api_change_endpoints (path);

-- Grants for the collector's own role. The role is created outside Flyway so no password sits in git
-- (scripts/create-collector-role.sh in dev). When the role does not exist yet, this is skipped and the script
-- applies the same grants later.
do $$
begin
    if exists (select 1 from pg_roles where rolname = 'driftline_collector') then
        grant select on vendors to driftline_collector;
        grant select, insert, update on sources, source_snapshots, llm_extractions, api_changes to driftline_collector;
        grant select, insert on api_change_endpoints to driftline_collector;
    end if;
end
$$;
