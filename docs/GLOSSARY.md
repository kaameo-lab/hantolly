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

**Display Exchange Rate**:
A Tenant-set, versioned USD-to-Tenant-currency rate used only to show LLM Cost and Margin in the Tenant's currency; recorded LLM Cost stays in USD.
_Avoid_: FX snapshot, Conversion rate, Settlement rate

**Margin**:
Revenue minus LLM Cost for a group of requests (by Feature, Customer, Plan, Node, or tag), shown in the Tenant's currency by converting LLM Cost at the Display Exchange Rate in effect when each request occurred.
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
Usage a Customer consumed beyond their Wallet—during a Hantolly outage, as allowed by their Shortfall Policy, or as an Overrun kept by their Overrun Policy—and still owes until settled by their Settlement Method.
_Avoid_: Negative balance, Debt, Overdraft, Overage

**Shortfall Policy**:
Whether new work may start when a Customer's Wallet cannot cover it: block it, or allow it into Arrears up to a limit.
_Avoid_: Overdraft setting, Credit limit

**Overrun**:
Usage from work that had already started and turned out larger than what the Customer's Wallet and allowed Arrears could cover.
_Avoid_: Overage, Excess, Overspend

**Overrun Policy**:
What happens to an Overrun: write it off as Uncollected Usage, or keep it as Arrears so the work can finish and the Customer pays later.
_Avoid_: Grace setting, Overage policy

**Uncollected Usage**:
An Overrun written off by the Overrun Policy; it never becomes Arrears, so the Tenant absorbs its LLM Cost.
_Avoid_: Bad debt, Loss, Arrears

**Settlement Method**:
How a Customer's Arrears get paid: offset from the next paid Grant, charged after the billing period closes, or settled manually by the Tenant.
_Avoid_: Payment method, Collection

**Manual Settlement**:
A payment the Tenant received outside Hantolly (such as a bank transfer) recorded against a Customer's Arrears; each payment settles at most once.
_Avoid_: Adjustment, Write-off, Repayment

**Journal Transaction**:
An immutable, balanced movement of units across two or more Accounts whose net sum is always zero.
_Avoid_: Transfer, Ledger row

### Ledger Module: Lots, Reservations & Lifecycle

**Lot**:
A single granted batch of units carrying its own paid value, optional expiration, source type, and remaining breakdown (available, held, consumed, expired, refunded).
_Avoid_: Bucket, Credit pack, Grant record

**Grant**:
The issuance of a new Lot into a Customer's Wallet from Issued; when the Customer's Settlement Method is next-Grant offset and the Lot was paid for, it first settles existing Arrears in FIFO order (free Lots such as promotions never settle Arrears).
_Avoid_: Top-up, Mint, Deposit

**Reservation**:
A time-bounded Hold placed before work starts, priced at the Feature's active Price Book version, taken from the Customer's Lots and, when the Wallet is short, from Arrears within the Shortfall Policy limit.
_Avoid_: Pre-auth, Quota lock

**Commit**:
Finalization of a Reservation for the actual quantity used, recognizing Lot revenue and releasing any unused remainder from the latest-expiring Lots first; usage beyond the reservation comes from the Wallet, then follows the Shortfall Policy, and any Overrun follows the Overrun Policy.
_Avoid_: Capture, Finalize, Charge

**Release**:
Cancellation or expiration of an unfinalized Reservation, returning held units to the Wallet (or to Expired if the underlying Lot has already expired).
_Avoid_: Void, Unlock, Refund

**Debit**:
Direct unit consumption without a prior Reservation, also used to reconcile offline failover usage; any part the Wallet cannot cover follows the Shortfall Policy, then the Overrun Policy.
_Avoid_: Deduction, Spend

**Adjustment**:
An operator's manual correction or gift of units to a Customer, with a recorded actor and reason; it never settles Arrears.
_Avoid_: Manual Settlement, Top-up, Fix

**Refund**:
Reversal of unused (available) or post-expiry (expired) units from a specific Lot back to Issued, bounded by the Lot's unrefunded, unrecognized paid value.
_Avoid_: Chargeback, Release, Reversal

**Recognized Revenue**:
The money earned from a Lot's consumed units, in proportion to what the Lot was paid, with rounding that never drifts across partial consumptions.
_Avoid_: Billed amount, Recognized cost, Estimated Revenue
