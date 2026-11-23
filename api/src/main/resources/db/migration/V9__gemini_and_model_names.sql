-- Gemini as a vendor, and model names (decisions/0029, research/gemini.md).

-- Declared versions are the API versions Google publishes (v1beta is the one watched).
insert into vendors (slug, name, version_pattern, version_hint)
values ('gemini', 'Google Gemini', '^v1(beta|alpha)?$', 'v1beta');

-- Found usage can be a model name the code uses, not only an endpoint. Model rows have no path.
alter table found_usage add column model text;
alter table found_usage alter column path drop not null;
alter table found_usage drop constraint ck_found_usage_kind;
alter table found_usage add constraint ck_found_usage_kind check (
    (kind in ('sdk', 'url') and path is not null)
    or (kind = 'model' and model is not null and length(btrim(model)) between 1 and 200));
create index ix_found_usage_vendor_model on found_usage (vendor_id, model) where model is not null;

-- Model names a change names (for example a model being shut down), extracted by the LLM step.
alter table api_changes add column models text[];
