# Hantolly (한톨리)

> Subtract the cost. See the margin. Bill exactly.

English | [한국어](README.ko.md)

**Hantolly** blends the Korean *han tol* (한 톨, "not a single grain missed") with the English *tally*. It is an open-source double-entry credit ledger and usage metering engine built with Kotlin, Spring Boot 4, and PostgreSQL.

**Status: Phase 1 (Ledger Core & Correctness Proof) in active development.**

## Modules

| Module | License | Responsibility |
| --- | --- | --- |
| `hantolly-core` | AGPL-3.0 | Dependency-free shared value types (`LedgerAmount` micro-unit quantity, `UuidV7`) |
| `hantolly-schema` | AGPL-3.0 | Flyway migrations and jOOQ classes generated from them in a PostgreSQL container |
| `hantolly-ledger` | AGPL-3.0 | Unit-agnostic double-entry ledger, FIFO lots, reserve/commit/release, lazy expiry, refunds, arrears settlement |
| `hantolly-metering` | AGPL-3.0 | Usage metering, `READ COMMITTED` idempotency guard, 3 pricing rules, 3-tier USD cost, margin queries. Never depends on the ledger |
| `hantolly-api` | AGPL-3.0 | Spring Boot 4 REST server, Flyway schema, expiry & outbox workers |
| `hantolly-proof` | AGPL-3.0 | SQL invariant verifier (`I1`–`I9`) and fault-injection benchmark harness (`S1`–`S8`) |
| `hantolly-api-model` | Apache-2.0 | Shared REST DTOs, strict decimal amount parser, error codes |
| `hantolly-sdk` | Apache-2.0 | Kotlin client with per-feature `ALLOW`/`BLOCK` failover and offline debit queue |

## Verification

```bash
./gradlew check
```

## License

- Server, ledger, metering, proof harness: `AGPL-3.0-only`
- SDK and API models: `Apache-2.0`

See [`LICENSING.md`](LICENSING.md) for details.
