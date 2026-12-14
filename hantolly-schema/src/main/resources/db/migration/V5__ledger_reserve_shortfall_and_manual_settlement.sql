-- Ledger module: reservations may hold Arrears within the shortfall limit, and manual settlement (ADR-0008).

-- Part of a reservation's hold may come from Arrears instead of lots. The limit and the non-outage
-- Arrears owed at reserve time are kept so the Arrears item created at commit can prove I10b.
ALTER TABLE reservation ADD COLUMN arrears_held BIGINT NOT NULL DEFAULT 0;
ALTER TABLE reservation ADD CONSTRAINT reservation_arrears_held_check CHECK (arrears_held >= 0 AND arrears_held <= amount);
ALTER TABLE reservation ADD COLUMN shortfall_limit BIGINT;
ALTER TABLE reservation ADD COLUMN arrears_owed_before BIGINT;

-- A commit can record two SHORTFALL items in one transaction (held Arrears used, then overflow within the limit).
ALTER TABLE arrears_item DROP CONSTRAINT uq_arrears_item_txn_reason;

-- I10b: a SHORTFALL item never takes the customer's open non-outage Arrears above the limit in effect.
ALTER TABLE arrears_item ADD COLUMN shortfall_limit BIGINT;
ALTER TABLE arrears_item ADD COLUMN owed_before BIGINT;
ALTER TABLE arrears_item ADD CONSTRAINT arrears_item_shortfall_within_limit CHECK (
  reason <> 'SHORTFALL'
  OR (shortfall_limit IS NOT NULL AND owed_before IS NOT NULL AND owed_before + amount <= shortfall_limit)
);

-- Manual settlement creates a POSTPAID lot per payment. Look the generated CHECK name up rather than guessing it.
DO $$
DECLARE
  v_name TEXT;
BEGIN
  SELECT conname INTO v_name
    FROM pg_constraint
   WHERE conrelid = 'ledger_lot'::regclass
     AND contype = 'c'
     AND pg_get_constraintdef(oid) LIKE '%source_type%';
  IF v_name IS NULL THEN
    RAISE EXCEPTION 'ledger_lot source_type check constraint not found';
  END IF;
  EXECUTE format('ALTER TABLE ledger_lot DROP CONSTRAINT %I', v_name);
END $$;
ALTER TABLE ledger_lot ADD CONSTRAINT ledger_lot_source_type_check
  CHECK (source_type IN ('SUBSCRIPTION', 'TOPUP', 'PROMO', 'CONTRACT', 'ADJUST', 'POSTPAID'));

-- I10c: one payment settles exactly once.
CREATE UNIQUE INDEX uq_ledger_lot_postpaid_payment ON ledger_lot (tenant_id, source_ref) WHERE source_type = 'POSTPAID';
