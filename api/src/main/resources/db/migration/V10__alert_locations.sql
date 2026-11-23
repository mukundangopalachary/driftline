-- Where in a project's code an alert applies (Stage 4 step 5, decisions/0030). Copied from the scan's found usage
-- when the change is matched, so the reference survives later rescans, which replace found usage.
create table alert_locations (
    id             uuid        not null default gen_random_uuid(),
    alert_id       uuid        not null,
    repository_id  uuid        not null,
    file           text        not null,
    line           integer     not null,
    col            integer     not null,
    created_at     timestamptz not null default now(),
    constraint pk_alert_locations primary key (id),
    constraint uq_alert_locations unique (alert_id, repository_id, file, line, col),
    constraint fk_alert_locations_alert foreign key (alert_id) references alerts (id) on delete cascade,
    constraint fk_alert_locations_repository foreign key (repository_id) references repositories (id) on delete cascade,
    constraint ck_alert_locations_position check (line >= 1 and col >= 1)
);
create index ix_alert_locations_alert_id on alert_locations (alert_id);
create index ix_alert_locations_repository_id on alert_locations (repository_id);
