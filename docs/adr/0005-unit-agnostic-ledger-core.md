---
status: accepted
---

# Unit-agnostic ledger core

`hantolly-ledger` models quantities as unit-agnostic `LedgerAmount` (scaled 1/1,000,000 micro-unit integers) and Lot cost basis in generic minor currency units (`paid_minor`, `recognized_minor`, `refunded_minor`), forbidding domain-specific terms such as `credit`, `krw`, or payment-gateway names inside the module. Presentation terms (`CreditAmount`, `paidKrw`) live strictly in `hantolly-api-model` and `hantolly-api`.

## Considered Options

- **Hardcode Credits and KRW inside `hantolly-ledger`**: Rejected because it couples the double-entry engine to a single product vocabulary and currency, preventing reuse as a general unit-accounting library (e.g., budgets, tokens, or other currencies) without rewriting the core.

## Consequences

- `LedgerAmount` and `UuidV7` live in `hantolly-core`, a dependency-free module shared with `hantolly-metering`, so metering can use the same unit-agnostic quantity without depending on the ledger (ADR-0006). `hantolly-core` follows the same no-domain-terms rule.
- `hantolly-ledger` depends only on `hantolly-core`, `spring-jdbc`, and `spring-tx` (no Spring Web or gateway SDKs), and API adapters translate between `CreditAmount` / `KRW` and `LedgerAmount` / `minor` at the boundary.
