-- Stage 4: repositories connected to projects, scans of a commit, and the usage each scan found.
-- Decisions: docs/decisions/0026 (approach, retries, limits), 0027 (tree-sitter). Conventions: 0013.
-- Written by the scan service (Java), read by the API and the matcher.

-- A GitHub repository connected to a project. installation_id comes from the GitHub App (Stage 4 step 4).
create table repositories (
    id               uuid        not null default gen_random_uuid(),
    project_id       uuid        not null,
    provider         text        not null default 'github',
    owner            text        not null,
    name             text        not null,
    installation_id  bigint,
    default_branch   text,
    created_at       timestamptz not null default now(),
    updated_at       timestamptz not null default now(),
    constraint pk_repositories primary key (id),
    constraint uq_repositories_project_repo unique (project_id, provider, owner, name),
    constraint fk_repositories_project foreign key (project_id) references projects (id) on delete cascade,
    constraint ck_repositories_provider check (provider in ('github')),
    constraint ck_repositories_owner check (length(btrim(owner)) between 1 and 100),
    constraint ck_repositories_name check (length(btrim(name)) between 1 and 100)
);
create index ix_repositories_project_id on repositories (project_id);

-- One scan of one commit. The unique key is the idempotency rule of 0026: a commit is scanned once.
-- attempts counts every start, including ones whose worker died, so a job that keeps killing workers stops.
create table scans (
    id             uuid        not null default gen_random_uuid(),
    repository_id  uuid        not null,
    commit_sha     text        not null,
    status         text        not null default 'queued',
    attempts       integer     not null default 0,
    files_scanned  integer,
    files_skipped  integer,
    truncated      text,
    error          text,
    queued_at      timestamptz not null default now(),
    started_at     timestamptz,
    finished_at    timestamptz,
    created_at     timestamptz not null default now(),
    updated_at     timestamptz not null default now(),
    constraint pk_scans primary key (id),
    constraint uq_scans_repository_commit unique (repository_id, commit_sha),
    constraint fk_scans_repository foreign key (repository_id) references repositories (id) on delete cascade,
    constraint ck_scans_commit_sha check (commit_sha ~ '^[0-9a-f]{40}$'),
    constraint ck_scans_status check (status in ('queued', 'running', 'succeeded', 'failed')),
    constraint ck_scans_attempts check (attempts >= 0),
    constraint ck_scans_truncated check (truncated is null or truncated in ('max_files', 'max_time')),
    constraint ck_scans_finished check ((status in ('succeeded', 'failed')) = (finished_at is not null))
);
create index ix_scans_repository_id on scans (repository_id, queued_at desc);

-- Vendor API usage a scan found, with file and line (plan.md Stage 4). Replaced as a whole when a scan reruns.
create table found_usage (
    id           uuid        not null default gen_random_uuid(),
    scan_id      uuid        not null,
    vendor_id    uuid        not null,
    http_method  text,
    path         text        not null,
    file         text        not null,
    line         integer     not null,
    col          integer     not null,
    kind         text        not null,
    symbol       text        not null,
    created_at   timestamptz not null default now(),
    constraint pk_found_usage primary key (id),
    constraint fk_found_usage_scan foreign key (scan_id) references scans (id) on delete cascade,
    constraint fk_found_usage_vendor foreign key (vendor_id) references vendors (id) on delete restrict,
    constraint ck_found_usage_method check (
        http_method is null or http_method in ('GET', 'POST', 'PUT', 'PATCH', 'DELETE', 'HEAD', 'OPTIONS')),
    constraint ck_found_usage_kind check (kind in ('sdk', 'url')),
    constraint ck_found_usage_position check (line >= 1 and col >= 1)
);
create index ix_found_usage_scan_id on found_usage (scan_id);
create index ix_found_usage_vendor_path on found_usage (vendor_id, path);
