-- Keys the runtime client library uses to send batches (decisions/0034). One project per key. The key itself is
-- shown once at creation; only its SHA-256 (the keys are long random values, so a slow hash adds nothing) is kept.
create table project_api_keys (
    id           uuid        not null default gen_random_uuid(),
    project_id   uuid        not null,
    name         text        not null,
    key_prefix   text        not null,
    key_hash     text        not null,
    created_at   timestamptz not null default now(),
    last_used_at timestamptz,
    revoked_at   timestamptz,
    constraint pk_project_api_keys primary key (id),
    constraint fk_project_api_keys_project foreign key (project_id) references projects (id) on delete cascade,
    constraint uq_project_api_keys_hash unique (key_hash),
    constraint ck_project_api_keys_name check (char_length(name) between 1 and 100)
);

create index ix_project_api_keys_project_id on project_api_keys (project_id);
