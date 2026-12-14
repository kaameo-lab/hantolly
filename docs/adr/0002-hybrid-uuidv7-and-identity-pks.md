---
status: accepted
---

# Hybrid UUIDv7 and IDENTITY primary keys

Externally exposed identifiers (`tenant_id`, `tenant_api_key.id`, `journal_txn.id`, `ledger_lot.id`, `reservation.id`) use monotonic UUIDv7 (`UUID`), while internal-only high-frequency tables (`account`, `journal_entry`, `lot_consumption`, `outbox`, `arrears_item`, `uncollected_usage`) use 8-byte `BIGINT GENERATED ALWAYS AS IDENTITY`. Monotonic UUIDv7 prevents Tenants or end users from enumerating Tenant count, API key count, or transaction volume while preserving B-tree append locality and FIFO `ORDER BY id` ordering; keeping internal join-heavy tables at 8 bytes minimizes index size and improves buffer cache hit rates under high concurrency.

## Considered Options

- **All `BIGSERIAL` / `IDENTITY`**: Rejected because exposed sequential IDs leak Tenant count, Lot count, and transaction volume across API responses and URLs.
- **UUIDv4 everywhere**: Rejected because random keys cause severe PostgreSQL B-tree page splits and cache thrashing on append-heavy ledger tables.
- **UUIDv7 everywhere**: Viable, but doubles PK/FK width on `account` and `journal_entry` (2–4 rows per Journal Transaction) with no security benefit since those internal row IDs are never exposed via the API.

## Consequences

- API responses and pagination cursors must never expose internal `BIGINT` IDs (`account.id`, `journal_entry.id`, `lot_consumption.id`, `outbox.id`).
