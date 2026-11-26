-- Account deletion (decisions/0033, 0035). Deleting a user cascades to everything of theirs except the audit trail,
-- which stays. account_deletions remembers who was deleted and which projects they had, so the daily job can null the
-- names in their audit events after 30 days. It has no foreign keys on purpose, and a row is removed once processed.
alter table audit_events drop constraint ck_audit_events_action;
alter table audit_events add constraint ck_audit_events_action check (action in (
    'installation.linked', 'installation.removed', 'repository.connected', 'repository.disconnected',
    'scan.requested', 'archive.downloaded', 'scan.finished', 'scan.failed', 'usage.viewed', 'scan_data.purged',
    'account.deleted'));

create table account_deletions (
    user_id     uuid        not null,
    project_ids uuid[]      not null,
    deleted_at  timestamptz not null default now(),
    constraint pk_account_deletions primary key (user_id)
);
create index ix_account_deletions_deleted_at on account_deletions (deleted_at);
