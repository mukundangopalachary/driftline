-- Runtime observation rollups, written by the aggregator service (decisions/0034). Windows: hourly 30 days, daily 13
-- months, endpoints dropped after 13 months unseen, processed batch ids 7 days. The aggregator rolls hourly into daily.
-- api_version is '' when unknown so it can be part of the primary key.
create table runtime_batches (
    batch_id     uuid        not null,
    project_id   uuid        not null,
    processed_at timestamptz not null default now(),
    constraint pk_runtime_batches primary key (batch_id),
    constraint fk_runtime_batches_project foreign key (project_id) references projects (id) on delete cascade
);
create index ix_runtime_batches_project_id on runtime_batches (project_id);
create index ix_runtime_batches_processed_at on runtime_batches (processed_at);

create table runtime_hourly (
    project_id   uuid        not null,
    vendor       text        not null,
    method       text        not null,
    path         text        not null,
    api_version  text        not null default '',
    status_class text        not null,
    bucket       timestamptz not null,
    calls        bigint      not null,
    constraint pk_runtime_hourly primary key (project_id, vendor, method, path, api_version, status_class, bucket),
    constraint fk_runtime_hourly_project foreign key (project_id) references projects (id) on delete cascade,
    constraint ck_runtime_hourly_calls check (calls > 0)
);
create index ix_runtime_hourly_bucket on runtime_hourly (bucket);

create table runtime_daily (
    project_id   uuid   not null,
    vendor       text   not null,
    method       text   not null,
    path         text   not null,
    api_version  text   not null default '',
    status_class text   not null,
    day          date   not null,
    calls        bigint not null,
    constraint pk_runtime_daily primary key (project_id, vendor, method, path, api_version, status_class, day),
    constraint fk_runtime_daily_project foreign key (project_id) references projects (id) on delete cascade,
    constraint ck_runtime_daily_calls check (calls > 0)
);
create index ix_runtime_daily_day on runtime_daily (day);

create table runtime_endpoints (
    project_id   uuid        not null,
    vendor       text        not null,
    method       text        not null,
    path         text        not null,
    api_version  text        not null default '',
    first_seen   timestamptz not null,
    last_seen    timestamptz not null,
    deprecation  text,
    sunset       text,
    constraint pk_runtime_endpoints primary key (project_id, vendor, method, path, api_version),
    constraint fk_runtime_endpoints_project foreign key (project_id) references projects (id) on delete cascade
);
create index ix_runtime_endpoints_last_seen on runtime_endpoints (last_seen);
