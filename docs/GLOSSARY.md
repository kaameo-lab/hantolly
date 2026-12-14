# Hantolly Metering, Pricing & Ledger

Hantolly meters a Tenant's usage, rates it into Credits with the Tenant's Pricing Rules, and sets it against LLM Cost to show Margin. An optional ledger module also holds Customer credit balances in a double-entry ledger so every unit is accounted for exactly once and every Lot's earned revenue is traceable.

## Language

### Actors & Scope

**Tenant**:
A company operating on Hantolly that meters usage, defines pricing, and bills its end users.
_Avoid_: Organization, Merchant, Client

**Customer**:
An end user or customer workspace belonging to a Tenant whose usage, and optionally balances and Lots, Hantolly tracks.
_Avoid_: User, Account, Buyer

**Feature**:
A billable capability exposed by a Tenant to which a Pricing Rule, usage, cost, and revenue are attributed.
_Avoid_: Action, Event type, Endpoint

**Plan**:
A Tenant's offering that a Customer subscribes to, defining the price paid, the Credits granted for it, and the Customer's default Shortfall Policy and Settlement Method.
_Avoid_: Tier, Package, Price Book

### Metering & Pricing

**Credit**:
The unit a Tenant sells to its Customers and in which usage is rated.
_Avoid_: Point, Token, Coin

**Pricing Rule**:
How a Feature's usage turns into Credits: a fixed amount per request, quantity times a unit price, or per-model token rates summed across Nodes.
_Avoid_: Tariff, Price formula

**Price Book**:
The versioned schedule of Pricing Rules per Feature; each rating uses the version in effect when the usage occurred.
_Avoid_: Rate card, Plan

**Rating**:
Applying the Price Book version in effect to one request's usage to produce its rated Credits.
_Avoid_: Pricing, Charging, Billing

**Usage Event**:
An idempotent, request-level record of one rated request: its rated Credits, the Price Book version it used, its Estimated Revenue, and its Nodes.
_Avoid_: Metric log, Telemetry event

**Node**:
One LLM call step within a request (for example, a planner or writer step of an agent graph), carrying its model, token counts, and LLM Cost.
_Avoid_: Span, Step, Call

**Model Price Book**:
A Tenant-managed, versioned catalog of LLM provider prices in USD per 1,000,000 input, output, cache-read, and cache-write tokens.
_Avoid_: Provider billing table, Token price list

**LLM Cost**:
What a request's LLM calls cost the Tenant at the provider, always in USD and never converted to or mixed with Credits.
_Avoid_: Price, Spend, Charge

**Cost Source**:
How a Node's LLM Cost was determined: reported by the caller, computed from the Model Price Book, or unpriced (no price available; recorded as zero without blocking Rating).
_Avoid_: Cost type, Price origin

**Estimated Revenue**:
The money a Usage Event is assumed to earn, from rated Credits times the Plan's average price per Credit unless a Revenue Event overrides it.
_Avoid_: Recognized Revenue, Billed amount

**Revenue Event**:
A Tenant-reported record of what a request actually earned, sent by Tenants that keep their own balance store to correct Estimated Revenue.
_Avoid_: Payment, Invoice line

**Margin**:
Revenue set against LLM Cost for a group of requests (by Feature, Customer, Plan, Node, or tag); revenue is in the Tenant's currency and LLM Cost in USD, so the two are shown side by side, not netted.
_Avoid_: Profit, Markup

### Ledger Module: Accounts & Policies

**Ledger Unit**:
The unit-agnostic quantity tracked by the ledger core, presented as Credits to Tenants.
_Avoid_: Token, Point

**Account**:
A typed ledger bucket where units reside—either a Customer bucket (Wallet, Hold, Arrears) or a Tenant-level system account (Issued, Consumed, Expired).
_Avoid_: Customer, User profile

**Wallet**:
A Customer's available, spendable unit balance; never drops below zero.
_Avoid_: Balance, Credit pool

**Hold**:
Units temporarily reserved from a Customer's Wallet while an in-flight operation executes.
_Avoid_: Lock, Pending balance

**Arrears**:
Usage a Customer consumed beyond their Wallet (during a Hantolly outage, or as allowed by their Shortfall Policy) and still owes until settled by their Settlement Method.
_Avoid_: Negative balance, Debt, Overdraft, Overage

**Shortfall Policy**:
What happens when a Customer's Wallet cannot cover usage: block it, or allow it into Arrears up to a limit.
_Avoid_: Overdraft setting, Credit limit

**Settlement Method**:
How a Customer's Arrears get paid: offset from the next Grant, charged after the billing period closes, or settled manually by the Tenant.
_Avoid_: Payment method, Collection

**Journal Transaction**:
An immutable, balanced movement of units across two or more Accounts whose net sum is always zero.
_Avoid_: Transfer, Ledger row

### Ledger Module: Lots, Reservations & Lifecycle

**Lot**:
A single granted batch of units carrying its own paid value, optional expiration, source type, and remaining breakdown (available, held, consumed, expired, refunded).
_Avoid_: Bucket, Credit pack, Grant record

**Grant**:
The issuance of a new Lot into a Customer's Wallet from Issued, automatically settling any existing Arrears in FIFO order.
_Avoid_: Top-up, Mint, Deposit

**Reservation**:
A time-bounded Hold against one or more Lots priced at the Feature's active Price Book version before work starts.
_Avoid_: Pre-auth, Quota lock

**Commit**:
Finalization of a Reservation for the actual quantity used (up to the reserved quantity), recognizing Lot revenue and releasing any unused remainder from the latest-expiring Lots first.
_Avoid_: Capture, Finalize, Charge

**Release**:
Cancellation or expiration of an unfinalized Reservation, returning held units to the Wallet (or to Expired if the underlying Lot has already expired).
_Avoid_: Void, Unlock, Refund

**Debit**:
Direct unit consumption without a prior Reservation, also used to reconcile offline failover usage and record Arrears when the Wallet is insufficient.
_Avoid_: Deduction, Spend

**Refund**:
Reversal of unused (available) or post-expiry (expired) units from a specific Lot back to Issued, bounded by the Lot's unrefunded, unrecognized paid value.
_Avoid_: Chargeback, Release, Reversal

**Recognized Revenue**:
The money earned from a Lot's consumed units, in proportion to what the Lot was paid, with rounding that never drifts across partial consumptions.
_Avoid_: Billed amount, Recognized cost, Estimated Revenue
