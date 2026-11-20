-- Per-vendor API version rules, and an optional (unknown) version on a declaration.
-- Decisions: docs/decisions/0016-vendor-registry-and-declared-usage.md.

-- A vendor's version_pattern is a regular expression the declared version must match, and version_hint is the
-- example shown to the user. Both null means no rule known: any text is accepted.
alter table vendors add column version_pattern text;
alter table vendors add column version_hint text;

-- Only formats checked against the vendor's own docs (2026-11-20). Twilio, SendGrid and Slack are not verified, so
-- they stay free text until someone checks them.
update vendors set version_pattern = '^\d{4}-\d{2}-\d{2}(\.[a-z]+)?$', version_hint = '2024-09-30.acacia' where slug = 'stripe';
update vendors set version_pattern = '^\d{4}-\d{2}-\d{2}$',             version_hint = '2022-11-28'       where slug = 'github';
update vendors set version_pattern = '^\d{4}-(01|04|07|10)$',            version_hint = '2025-01'          where slug = 'shopify';
update vendors set version_pattern = '^\d{4}-\d{2}-\d{2}$',             version_hint = '2023-06-01'       where slug = 'anthropic';
update vendors set version_pattern = '^v\d+$',                            version_hint = 'v1'               where slug = 'openai';

-- A declaration may leave the version unknown (null). The unique rule treats null as one value.
alter table declared_usage alter column api_version drop not null;
alter table declared_usage drop constraint ck_declared_usage_api_version;
alter table declared_usage add constraint ck_declared_usage_api_version
    check (api_version is null or length(btrim(api_version)) between 1 and 50);
alter table declared_usage drop constraint uq_declared_usage_project_vendor_version;
create unique index uq_declared_usage_project_vendor_version
    on declared_usage (project_id, vendor_id, coalesce(api_version, ''));
