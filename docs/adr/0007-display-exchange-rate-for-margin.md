---
status: accepted
---

# Display-time exchange rate for margin

Revenue is in the Tenant's currency (KRW) while LLM Cost is recorded in USD, so Margin cannot be netted without a rate. We keep recording LLM Cost only in USD and convert it to the Tenant's currency at query time, using a Tenant-set, versioned Display Exchange Rate in effect when each request occurred; Margin responses show the USD cost and the rate used next to the converted figures. This follows how brokerage apps (Toss Securities, Interactive Brokers) keep the original-currency amount and label every converted figure with its rate, and it keeps ADR-0006's rule that missing FX data never blocks recording usage.

## Considered Options

- **Show revenue and USD cost side by side without netting** (the Phase 1 API as first shipped): Rejected because the product promise is to show Margin, and Tenants could not tell whether a Feature loses money.
- **Pin an exchange rate onto every Usage Event when it is recorded (Stripe balance-transaction style)**: Deferred until a pilot needs accounting-grade monthly closes. It makes every record depend on a rate being present at write time, which ADR-0006 rejected for Phase 1.

## Consequences

- A request with no Display Exchange Rate in effect still reports its USD cost; only its converted cost and net Margin are left empty.
- Changing a past Display Exchange Rate changes past Margin reports. It never changes recorded usage, credits, or USD cost.
- Splitting a Margin change into usage-driven and rate-driven parts (like a brokerage FX P&L line) becomes possible for the price-change comparison report.
