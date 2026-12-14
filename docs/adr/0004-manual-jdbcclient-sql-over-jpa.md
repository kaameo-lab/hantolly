---
status: superseded by ADR-0009
---

# Manual SQL via Spring JdbcClient instead of JPA

All ledger and metering persistence uses explicit PostgreSQL SQL through Spring `JdbcClient` and Flyway migrations; Spring Data JPA and Hibernate are explicitly forbidden in `hantolly-ledger` (enforced by `verifyLicenseBoundary`). Financial ledger paths rely on exact row-lock ordering (`FOR UPDATE`), conditional updates (`WHERE balance >= :amount`) whose affected row count determines balance sufficiency, `ON CONFLICT DO NOTHING RETURNING` under `READ COMMITTED`, and PostgreSQL `now()` transaction timestamps—all of which are obscured or broken by ORM dirty-checking and flush reordering.

## Considered Options

- **Spring Data JPA / Hibernate**: Rejected because entity caching, deferred flush ordering, and implicit query generation make deadlock prevention and exact lock timing hard to prove.
- **jOOQ**: Considered for type-safe SQL, but adds code-generation build complexity unnecessary for ~10 core tables.

## Consequences

- SQL statements and row mappers are maintained explicitly alongside `V1__phase1_core.sql`, and correctness is verified directly against real PostgreSQL 16 containers in `hantolly-proof`.
