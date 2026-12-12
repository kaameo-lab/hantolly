---
status: accepted
---

# Customer-only balance snapshots and Wallet-first lock ordering

Only Customer Accounts (`Wallet`, `Hold`, `Arrears`) maintain a mutable `balance` snapshot updated in the same transaction as `journal_entry`; Tenant-level system Accounts (`Issued`, `Consumed`, `Expired`) keep `balance = NULL` and are derived by summing `journal_entry`. Every mutating transaction—both online API calls (`Grant`, `Reserve`, `Commit`, `Release`, `Debit`, `Refund`) and background expiry sweepers—must acquire a `FOR UPDATE` row lock on `account(WALLET)` first before locking `Hold`, `Arrears`, `Reservation`, or `Lot` rows.

## Considered Options

- **Maintain `balance` snapshots on all Accounts**: Rejected because every Customer's `Commit` or `Grant` across a Tenant would contend on the same `Issued` or `Consumed` row, creating a tenant-wide lock bottleneck.
- **Sum `journal_entry` on every `Reserve` (no snapshots)**: Rejected because balance checks slow down as a Customer accumulates history and require a separate lock anchor anyway.
- **Lock `Reservation` or `Lot` first in background sweepers**: Rejected because it inverts lock order against online `Commit`/`Release` paths and causes deadlocks.

## Consequences

- Sweepers must fetch candidate IDs with a non-locking `SELECT`, then re-check eligibility inside a per-Customer transaction after locking `account(WALLET)` first.
- Invariant checks (`I2`, `I5`) continuously verify that Customer snapshots match both `journal_entry` sums and `ledger_lot` totals.
