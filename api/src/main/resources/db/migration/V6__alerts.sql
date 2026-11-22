-- Stage 3: impact matching and alerts. Decisions: docs/decisions/0024 (matcher and notifier in the API),
-- 0025 (delivery modes, deduplication, Brevo email, Slack). Conventions: 0013.

-- Where alert emails go: the GitHub primary verified address, refreshed at each login (0025). Null when GitHub
-- gave none, then the user gets no email alerts.
alter table users add column email text;
-- Billing is not built (plan.md Stage 7). Set by hand for now.
alter table users add column plan text not null default 'free';
alter table users add constraint ck_users_plan check (plan in ('free', 'premium'));

-- Null means "follow the plan's default" (free: digest, premium: high_immediate), so an upgrade changes it with
-- nothing to migrate. An explicit choice is kept. 'immediate' is premium only, checked by the API (0025).
alter table projects add column alert_mode text;
alter table projects add constraint ck_projects_alert_mode
    check (alert_mode is null or alert_mode in ('digest', 'high_immediate', 'immediate'));
-- A Slack incoming webhook. A secret: never returned in full by the API.
alter table projects add column slack_webhook_url text;
alter table projects add constraint ck_projects_slack_webhook_url
    check (slack_webhook_url is null or slack_webhook_url like 'https://hooks.slack.com/%');

-- A muted vendor still gets alerts, visible in the dashboard, but nothing is sent (0025).
create table vendor_mutes (
    project_id  uuid        not null,
    vendor_id   uuid        not null,
    created_at  timestamptz not null default now(),
    constraint pk_vendor_mutes primary key (project_id, vendor_id),
    constraint fk_vendor_mutes_project foreign key (project_id) references projects (id) on delete cascade,
    constraint fk_vendor_mutes_vendor foreign key (vendor_id) references vendors (id) on delete restrict
);
create index ix_vendor_mutes_vendor_id on vendor_mutes (vendor_id);

-- Which accepted changes the matcher has handled. Kept apart from api_changes, which only the collector writes
-- (0019). A row exists once a change was matched against every project, whether or not it produced alerts.
create table matched_changes (
    api_change_id  uuid        not null,
    matched_at     timestamptz not null default now(),
    constraint pk_matched_changes primary key (api_change_id),
    constraint fk_matched_changes_change foreign key (api_change_id) references api_changes (id) on delete cascade
);

-- One alert per project per change (0025). confidence_label says how Driftline knows the project is affected
-- (architecture.md): declared now, found in code from Stage 4, seen in traffic from Stage 6.
create table alerts (
    id                uuid        not null default gen_random_uuid(),
    project_id        uuid        not null,
    api_change_id     uuid        not null,
    confidence_label  text        not null default 'declared',
    acknowledged_at   timestamptz,
    snoozed_until     timestamptz,
    created_at        timestamptz not null default now(),
    updated_at        timestamptz not null default now(),
    constraint pk_alerts primary key (id),
    constraint uq_alerts_project_change unique (project_id, api_change_id),
    constraint fk_alerts_project foreign key (project_id) references projects (id) on delete cascade,
    constraint fk_alerts_change foreign key (api_change_id) references api_changes (id) on delete cascade,
    constraint ck_alerts_confidence_label check (confidence_label in ('declared', 'code', 'traffic'))
);
create index ix_alerts_api_change_id on alerts (api_change_id);
create index ix_alerts_project_id on alerts (project_id, created_at desc);

-- Every send, per alert, channel and kind. The unique key means the same thing is never sent twice (0025).
-- A failed send stays here with its error and is retried by the next run, up to a limit.
create table alert_deliveries (
    id          uuid        not null default gen_random_uuid(),
    alert_id    uuid        not null,
    channel     text        not null,
    kind        text        not null,
    status      text        not null default 'pending',
    attempts    integer     not null default 0,
    last_error  text,
    sent_at     timestamptz,
    created_at  timestamptz not null default now(),
    updated_at  timestamptz not null default now(),
    constraint pk_alert_deliveries primary key (id),
    constraint uq_alert_deliveries_alert_channel_kind unique (alert_id, channel, kind),
    constraint fk_alert_deliveries_alert foreign key (alert_id) references alerts (id) on delete cascade,
    constraint ck_alert_deliveries_channel check (channel in ('email', 'slack')),
    constraint ck_alert_deliveries_kind check (kind in ('immediate', 'digest', 'reminder')),
    constraint ck_alert_deliveries_status check (status in ('pending', 'sent', 'failed')),
    constraint ck_alert_deliveries_attempts check (attempts >= 0),
    constraint ck_alert_deliveries_sent check ((status = 'sent') = (sent_at is not null))
);
create index ix_alert_deliveries_unsent on alert_deliveries (created_at) where status <> 'sent';
