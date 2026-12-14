-- Ledger module rules from ADR-0008.

-- Commit may exceed the reserved amount: the overflow is charged from the wallet, arrears, or written off.
-- V1 declared this as an unnamed two-column CHECK, so look its generated name up instead of guessing it.
-- Fail loudly if it is missing: silently skipping would leave commits beyond the reservation rejected.
DO $$
DECLARE
  v_name TEXT;
BEGIN
  SELECT conname INTO v_name
    FROM pg_constraint
   WHERE conrelid = 'reservation'::regclass
     AND contype = 'c'
     AND pg_get_constraintdef(oid) LIKE '%committed%amount%';
  IF v_name IS NULL THEN
    RAISE EXCEPTION 'reservation committed <= amount check constraint not found';
  END IF;
  EXECUTE format('ALTER TABLE reservation DROP CONSTRAINT %I', v_name);
END $$;
ALTER TABLE reservation ADD CONSTRAINT reservation_committed_check CHECK (committed IS NULL OR committed >= 0);

-- One debit or commit can leave arrears for more than one reason (shortfall allowance, then overrun).
ALTER TABLE arrears_item DROP CONSTRAINT arrears_item_pkey;
ALTER TABLE arrears_item ADD COLUMN id BIGINT GENERATED ALWAYS AS IDENTITY PRIMARY KEY;
ALTER TABLE arrears_item ADD COLUMN reason TEXT NOT NULL DEFAULT 'OUTAGE';
ALTER TABLE arrears_item ALTER COLUMN reason DROP DEFAULT;
ALTER TABLE arrears_item ADD CONSTRAINT arrears_item_reason_check CHECK (reason IN ('OUTAGE', 'SHORTFALL', 'OVERRUN'));
ALTER TABLE arrears_item ADD CONSTRAINT uq_arrears_item_txn_reason UNIQUE (txn_id, reason);

-- Overrun written off by the overrun policy. Kept outside the double-entry journal; the tenant absorbs its cost.
CREATE TABLE uncollected_usage (
  id             BIGINT      GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
  tenant_id      UUID        NOT NULL,
  customer_id    TEXT        NOT NULL,
  feature        TEXT        NOT NULL,
  txn_id         UUID        REFERENCES journal_txn (id),
  reservation_id UUID        REFERENCES reservation (id),
  amount         BIGINT      NOT NULL CHECK (amount > 0),
  occurred_at    TIMESTAMPTZ NOT NULL,
  recorded_at    TIMESTAMPTZ NOT NULL DEFAULT now()
);
CREATE INDEX idx_uncollected_usage_customer ON uncollected_usage (tenant_id, customer_id, occurred_at);
