---
status: accepted
---

# jOOQ generated from the Flyway migrations, replacing hand-written JdbcClient SQL

We move persistence from string SQL through Spring `JdbcClient` to jOOQ, while keeping ADR-0004's reasons for rejecting JPA: the ledger still relies on conditional `UPDATE ... WHERE balance >= :amount` row counts, an explicit `FOR UPDATE` lock order (ADR-0003), and `INSERT ... ON CONFLICT DO NOTHING RETURNING`, and jOOQ expresses all of them as written SQL. What jOOQ adds is compile-time checking of table and column names and types, so a schema change shows up as compile errors instead of failing integration tests. The switch is made now, before release, while the store has about a dozen repository classes.

## Considered Options

- **Keep JdbcClient** (ADR-0004): Every SQL path is exercised against real PostgreSQL, but typos and missed schema changes surface only at test time, and the cost grows with every table.
- **JPA with JPQL, QueryDSL, or native queries**: Workable, but the ledger's core paths would become mostly native SQL and bulk updates that bypass the persistence context, adding flush-ordering and stale-entity risk without removing SQL.
- **Generate from the SQL files with jOOQ's DDLDatabase**: No Docker needed, but the migrations contain PL/pgSQL triggers and `DO` blocks the DDL parser would have to be told to skip.

## Consequences

- `hantolly-schema` owns the Flyway migrations and the generated classes (`com.hantolly.schema.jooq`). Its `generateJooq` task applies the migrations to a throwaway PostgreSQL container and generates from the real catalog; generated code is not committed and the task is up to date until a migration changes. Compiling the schema module therefore needs Docker, as the integration tests already do.
- jOOQ and JdbcClient share the Spring-managed connection and transaction, so repositories move one at a time; `InvariantChecker` keeps hand-written SQL so proofs do not depend on generated code.
- The jOOQ open-source edition targets the latest PostgreSQL releases. Generation against PostgreSQL 16 logs a version-mismatch warning that disappears on PostgreSQL 18, so the runtime, test, and codegen images should move together.
