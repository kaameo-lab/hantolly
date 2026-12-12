# Hantolly Ledger & Metering

Hantolly meters usage and tracks customer credit balances through a double-entry ledger so every unit of usage is accounted for exactly once and every lot's earned revenue is traceable.

## Language

### Actors & Scope

**Tenant**:
A company operating on Hantolly that meters usage, defines pricing, and bills its end users.
_Avoid_: Organization, Merchant, Client

**Customer**:
An end user or customer workspace belonging to a Tenant whose balances, lots, and usage Hantolly tracks.
_Avoid_: User, Account, Buyer

**Feature**:
A billable capability exposed by a Tenant to which fixed pricing and unit consumption are attributed.
_Avoid_: Action, Event type, Endpoint

### Double-Entry Accounts

**Account**:
A typed ledger bucket where units reside—either a Customer bucket (`Wallet`, `Hold`, `Arrears`) or a Tenant-level system account (`Issued`, `Consumed`, `Expired`).
_Avoid_: Customer, User profile

**Wallet**:
A Customer's available, spendable unit balance; never drops below zero.
_Avoid_: Balance, Credit pool

**Hold**:
Units temporarily reserved from a Customer's Wallet while an in-flight operation executes.
_Avoid_: Lock, Pending balance

**Arrears**:
Uncovered usage owed by a Customer when offline failover consumption exceeds the available Wallet; settled automatically on the next Grant.
_Avoid_: Negative balance, Debt, Overdraft

**Journal Transaction**:
An immutable, balanced movement of units across two or more Accounts whose net sum is always zero.
_Avoid_: Transfer, Ledger row

**Ledger Unit**:
The unit-agnostic quantity tracked by the ledger core (presented as Credits at the API boundary).
_Avoid_: Token, Point

### Lots, Reservations & Lifecycle

**Lot**:
A single granted batch of units carrying its own paid value, optional expiration, source type, and remaining breakdown (`available`, `held`, `consumed`, `expired`, `refunded`).
_Avoid_: Bucket, Credit pack, Grant record

**Grant**:
The issuance of a new Lot into a Customer's Wallet from `Issued`, automatically settling any existing Arrears in FIFO order.
_Avoid_: Top-up, Mint, Deposit

**Reservation**:
A time-bounded Hold against one or more Lots priced at the Feature's active Price Book version before work starts.
_Avoid_: Pre-auth, Quota lock

**Commit**:
Finalization of a Reservation for the actual quantity used (up to the reserved quantity), recognizing Lot revenue and releasing any unused remainder from the latest-expiring Lots first.
_Avoid_: Capture, Finalize, Charge

**Release**:
Cancellation or expiration of an unfinalized Reservation, returning held units to the Wallet (or to `Expired` if the underlying Lot has already expired).
_Avoid_: Void, Unlock, Refund

**Debit**:
Direct unit consumption without a prior Reservation, also used to reconcile offline failover usage and record Arrears when the Wallet is insufficient.
_Avoid_: Deduction, Spend

**Refund**:
Reversal of unused (`available`) or post-expiry (`expired`) units from a specific Lot back to `Issued`, bounded by the Lot's unrefunded, unrecognized paid value.
_Avoid_: Chargeback, Release, Reversal

**Price Book**:
A versioned schedule (`effective_from`) assigning each Feature one of three Pricing Rules (`FIXED_PER_REQUEST`, `QUANTITY_X_UNIT`, or `MODEL_TOKEN_RATES`) evaluated in exact integer micro-units.
_Avoid_: Tariff, Rate card, Plan

**Model Price Book**:
A tenant-managed, versioned catalog of LLM provider USD micro-dollar costs per 1,000,000 input, output, cache-read, and cache-write tokens.
_Avoid_: Provider billing table, Token price list

**Usage Event**:
An idempotent, request-level metering record (keyed by `Idempotency-Key`, correlated by optional `request_id`) capturing rated credits, pinned price version, estimated revenue, and child LLM node calls.
_Avoid_: Metric log, Telemetry event

**Cost Source**:
How a recorded LLM call's USD cost was determined: `REPORTED` (caller-supplied), `COMPUTED` (from the tenant's Model Price Book), or `UNPRICED` (no price available; recorded as zero without blocking credit rating).
_Avoid_: Cost type, Price origin

**Recognized Revenue**:
The monetary value earned from a Lot's consumed units, computed via cumulative floor rounding so rounding drift never accumulates across partial consumptions.
_Avoid_: Billed amount, Recognized cost
