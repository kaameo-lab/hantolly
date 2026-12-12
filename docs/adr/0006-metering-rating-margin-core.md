---
status: accepted
---

# Metering, rating, and margin as the core with optional ledger module

Hantolly centers its core workflow on **Metering → Pricing Rules → LLM Cost (USD) → Margin** (`hantolly-metering`, `hantolly-api`, `sdk-typescript`), while keeping the double-entry credit ledger (`hantolly-ledger`) as an optional module for tenants that do not maintain their own balance store. SDK integrations observe request boundaries and LangChain/LangGraph callbacks without wrapping LLM provider calls.

## Considered Options

- **Require the credit ledger and pre-flight reservations on every endpoint**: Rejected as the sole entry path because teams that already operate a balance store or want zero critical-path runtime coupling hesitate to put an external service in front of every LLM call.
- **Track LLM provider cost in KRW via mandatory daily FX rates**: Rejected for Phase 1 because provider billing is natively USD; storing USD micro-dollars (`cost_usd_micro`) avoids operational failures when FX snapshots are missing.

## Consequences

- `POST /api/v1/usage` requires an `Idempotency-Key` header (separate from correlation `request_id`) and pins both `price_book` and `model_price_book` `effective_from` versions so recalculation (`I12`) is 100% deterministic.
- `MODEL_TOKEN_RATES` stores per-token rates in micro-credits per 1,000,000 tokens (`TokenRate`), flooring per node in `BigInteger` so `sum(nodes) == total` always holds.
- Missing model cost entries fall back to `cost_source = 'UNPRICED'` (`0` micro-USD, surfaced via `unpricedCalls`) instead of breaking production credit rating.
- `GET /api/v1/margin` merges plan-estimated revenue with `revenue_event` overrides by `request_id` without double-counting, and returns `null` revenue for non-token rules under `group=node`.
