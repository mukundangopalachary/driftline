-- GitHub App installations Driftline has verified as belonging to a user (decisions/0028).
-- The installation_id GitHub sends to the setup URL can be spoofed, so a row is written only after the API checked,
-- as the app, that the installation's account is the user's own GitHub account.
create table github_installations (
    installation_id  bigint      not null,
    user_id          uuid        not null,
    account_id       bigint      not null,
    account_login    text        not null,
    created_at       timestamptz not null default now(),
    updated_at       timestamptz not null default now(),
    constraint pk_github_installations primary key (installation_id),
    constraint fk_github_installations_user foreign key (user_id) references users (id) on delete cascade
);
create index ix_github_installations_user_id on github_installations (user_id);
