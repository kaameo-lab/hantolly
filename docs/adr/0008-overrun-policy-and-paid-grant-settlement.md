---
status: accepted
---

# Overrun Policy and paid-Grant settlement in the ledger module

Hantolly does not wrap LLM calls, so it cannot stop work midway; it can only gate new work and decide what happens to usage after the fact. We therefore split two settings that the original plan merged: the Shortfall Policy decides whether new work may start, and a separate Overrun Policy decides whether usage from already-started work that exceeds the Wallet and allowed Arrears is written off as Uncollected Usage or kept as Arrears (so a Tenant can let one Feature run or one workflow finish, then prompt a top-up). Arrears are offset by a Grant only when the Customer's Settlement Method is next-Grant offset and the Lot was paid for, so a promotional Lot never silently erases debt and a period-billed Customer's Arrears stay on their invoice.

## Considered Options

- **Uncollected whenever the Shortfall Policy is block** (the 2026-12-12 plan): Rejected because Tenants that block new work still often want the in-flight request or workflow to finish and be paid for later.
- **Every Grant settles Arrears first** (the current ledger code): Rejected because a promotional Grant to a period-billed enterprise Customer would cancel invoiced Arrears and leave the Customer with no usable promotion.

## Consequences

- An Overrun kept as Arrears counts toward the Shortfall Policy limit and may exceed it; exceeding the limit only blocks new work.
- Commit may exceed the reserved quantity; the overflow goes to the Wallet, then Arrears, then the Overrun Policy. A request-end Debit no longer fails on a short Wallet, because the work has already run.
- Arrears items carry a reason (outage, shortfall, overrun), and written-off overruns are kept outside the journal as uncollected usage. The ledger receives the shortfall limit, Overrun Policy, and whether to offset on Grant from its caller; it stores no Plan settings itself.
- Where work stops (per request, per Feature run, per workflow) stays the Tenant's choice, expressed through Reservation scope and balance signals.
