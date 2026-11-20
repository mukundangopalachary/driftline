-- Stage 1 core tables. Conventions: docs/decisions/0013-schema-conventions.md.
-- Vendor registry shape: docs/decisions/0016-vendor-registry-and-declared-usage.md.

create table vendors (
    id          uuid        not null default gen_random_uuid(),
    slug        text        not null,
    name        text        not null,
    created_at  timestamptz not null default now(),
    constraint pk_vendors primary key (id),
    constraint uq_vendors_slug unique (slug),
    constraint ck_vendors_slug check (slug ~ '^[a-z0-9][a-z0-9-]*$')
);

create table projects (
    id          uuid        not null default gen_random_uuid(),
    user_id     uuid        not null,
    name        text        not null,
    created_at  timestamptz not null default now(),
    updated_at  timestamptz not null default now(),
    constraint pk_projects primary key (id),
    constraint fk_projects_user foreign key (user_id) references users (id) on delete cascade,
    constraint uq_projects_user_name unique (user_id, name),
    constraint ck_projects_name check (length(btrim(name)) between 1 and 100)
);
create index ix_projects_user_id on projects (user_id);

-- A project declares "I use vendor X, API version Y".
-- Deleting a project removes its declarations. A vendor in use cannot be deleted (restrict).
create table declared_usage (
    id           uuid        not null default gen_random_uuid(),
    project_id   uuid        not null,
    vendor_id    uuid        not null,
    api_version  text        not null,
    created_at   timestamptz not null default now(),
    constraint pk_declared_usage primary key (id),
    constraint fk_declared_usage_project foreign key (project_id) references projects (id) on delete cascade,
    constraint fk_declared_usage_vendor foreign key (vendor_id) references vendors (id) on delete restrict,
    constraint uq_declared_usage_project_vendor_version unique (project_id, vendor_id, api_version),
    constraint ck_declared_usage_api_version check (length(btrim(api_version)) between 1 and 50)
);
create index ix_declared_usage_project_id on declared_usage (project_id);
create index ix_declared_usage_vendor_id on declared_usage (vendor_id);
