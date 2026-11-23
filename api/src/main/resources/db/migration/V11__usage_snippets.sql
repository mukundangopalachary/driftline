-- A few lines of code around each found usage, with secrets masked by the scanner (decisions/0031).
-- Kept 30 days with the rest of an older scan's usage; the newest scan of each repository is always kept.
alter table found_usage add column snippet text;
alter table found_usage add constraint ck_found_usage_snippet check (snippet is null or length(snippet) <= 2000);
create index ix_scans_finished_at on scans (finished_at) where status = 'succeeded';
