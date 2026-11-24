-- Audit trail for access to customer repositories (decisions/0033, docs/design/audit-trail.md).
-- No foreign keys on purpose: disconnecting a repository or deleting a project must not delete the record that
-- Driftline had access. Owner and name are copied so a row stays readable after the repository is gone.
create table audit_events (
    id            uuid        not null default gen_random_uuid(),
    created_at    timestamptz not null default now(),
    action        text        not null,
    actor_type    text        not null,
    actor_user_id uuid,
    project_id    uuid,
    repository_id uuid,
    repo_owner    text,
    repo_name     text,
    scan_id       uuid,
    commit_sha    text,
    detail        jsonb       not null default '{}',
    constraint pk_audit_events primary key (id),
    constraint ck_audit_events_action check (action in (
        'installation.linked', 'installation.removed', 'repository.connected', 'repository.disconnected',
        'scan.requested', 'archive.downloaded', 'scan.finished', 'scan.failed', 'usage.viewed', 'scan_data.purged')),
    constraint ck_audit_events_actor check (actor_type in ('user', 'system', 'github'))
);

create index ix_audit_events_repository on audit_events (repository_id, created_at desc);
create index ix_audit_events_project on audit_events (project_id, created_at desc);
create index ix_audit_events_created_at on audit_events (created_at);

-- Append-only. Only the daily retention job may delete or update (it sets driftline.audit_maintenance for its
-- own transaction). This does not stop someone with database administrator rights.
create function audit_events_append_only() returns trigger language plpgsql as $$
begin
    if coalesce(current_setting('driftline.audit_maintenance', true), '') = 'on' then
        if tg_op = 'DELETE' then
            return old;
        end if;
        return new;
    end if;
    raise exception 'audit_events is append-only (%)', tg_op;
end;
$$;

create trigger tr_audit_events_append_only before update or delete on audit_events
    for each row execute function audit_events_append_only();
