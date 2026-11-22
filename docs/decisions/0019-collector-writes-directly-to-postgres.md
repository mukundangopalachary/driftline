# 0019: Collector writes directly to Postgres

- Date: 2026-11-22
- Decided by: owner ("the collector is gonna directly write to db through python without going to java, so the java backend fetches data from the db")
- Status: accepted

## Decision

The Python collector writes detected changes and its own source state straight into Postgres. It does not call the Java API and there is no queue between them. The Java backend only reads those tables.

## Consequences (Claude's notes, not owner decisions)

- The table is the contract between the two services. The `api` service still owns the schema and all Flyway migrations (`0013` rule 9). The collector never runs migrations and writes only to tables the schema defines. Collector tables are added by `api` migrations.
- Java's Bean validation no longer guards the data, so the guard moves to the database (not null, check constraints, a unique dedup key) and to validation in Python before insert.
- Re-runs must not duplicate: a unique dedup key on changes and insert-or-ignore on conflict.
- A separate Postgres role for the collector, limited to the tables it needs (write on collector tables, read on `vendors`). Not done yet.
- Java gets no push when a change lands. The Stage 3 matcher has to poll, or use Postgres `LISTEN/NOTIFY`, or a queue can be added later. Open.
- Deploy order matters: the collector depends on the schema version that `api` migrations produce. Collector tests should run against a real Postgres migrated by Flyway.

## Not decided here

- Source registry format (options listed to the owner, including a log file, none chosen).
- Table layout for changes and source state (a draft was shown, not recorded).
- LLM provider.
