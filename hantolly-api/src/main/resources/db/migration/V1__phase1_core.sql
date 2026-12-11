-- SPDX-FileCopyrightText: 2026 Jinsu Hong
-- SPDX-License-Identifier: AGPL-3.0-only

-- PK strategy:
--   - Externally exposed resources (journal_txn, ledger_lot, reservation): monotonic UUIDv7
--   - Internal high-frequency tables (tenant_api_key, account, journal_entry, lot_consumption, outbox):
--     8-byte BIGINT GENERATED ALWAYS AS IDENTITY for compact B-tree indexes and FK joins

-- 1. Tenant API keys
CREATE TABLE tenant_api_key (
  id          BIGINT GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
  tenant_id   BIGINT NOT NULL,
  key_prefix  TEXT   NOT NULL,
  key_hash    BYTEA  NOT NULL UNIQUE,
  scope       TEXT   NOT NULL CHECK (scope IN ('SERVER', 'ADMIN')),
  revoked_at  TIMESTAMPTZ,
  created_at  TIMESTAMPTZ NOT NULL DEFAULT now()
);
CREATE INDEX idx_tenant_api_key_tenant ON tenant_api_key (tenant_id) WHERE revoked_at IS NULL;

-- 2. Ledger accounts (only customer accounts maintain a balance snapshot)
CREATE TABLE account (
  id         BIGINT GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
  tenant_id  BIGINT NOT NULL,
  kind       TEXT   NOT NULL CHECK (kind IN ('ISSUED', 'WALLET', 'HOLD', 'ARREARS', 'CONSUMED', 'EXPIRED')),
  owner_ref  TEXT,
  balance    BIGINT,
  UNIQUE NULLS NOT DISTINCT (tenant_id, kind, owner_ref),
  CHECK (
    (kind IN ('WALLET', 'HOLD') AND balance IS NOT NULL AND balance >= 0) OR
    (kind = 'ARREARS'           AND balance IS NOT NULL AND balance <= 0) OR
    (kind IN ('ISSUED', 'CONSUMED', 'EXPIRED') AND balance IS NULL)
  )
);

-- 3. Immutable double-entry journal (retain 5+ years, UPDATE/DELETE forbidden)
CREATE TABLE journal_txn (
  id         UUID   PRIMARY KEY,
  tenant_id  BIGINT NOT NULL,
  type       TEXT   NOT NULL CHECK (type IN (
                'GRANT', 'RESERVE', 'COMMIT', 'RELEASE',
                'DEBIT', 'SETTLE', 'EXPIRE', 'REFUND', 'ADJUST'
             )),
  ref_id     TEXT,
  actor      TEXT,
  reason     TEXT,
  created_at TIMESTAMPTZ NOT NULL DEFAULT now()
);
CREATE INDEX idx_journal_txn_tenant_created ON journal_txn (tenant_id, created_at DESC);

CREATE TABLE journal_entry (
  id         BIGINT GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
  txn_id     UUID   NOT NULL REFERENCES journal_txn (id),
  account_id BIGINT NOT NULL REFERENCES account (id),
  amount     BIGINT NOT NULL CHECK (amount <> 0)
);
CREATE INDEX idx_journal_entry_txn     ON journal_entry (txn_id);
CREATE INDEX idx_journal_entry_account ON journal_entry (account_id, id DESC);

CREATE OR REPLACE FUNCTION fn_forbid_journal_mutation() RETURNS TRIGGER AS $$
BEGIN
  RAISE EXCEPTION 'journal tables are append-only';
END;
$$ LANGUAGE plpgsql;

CREATE TRIGGER trg_journal_txn_immutable
  BEFORE UPDATE OR DELETE ON journal_txn
  FOR EACH ROW EXECUTE FUNCTION fn_forbid_journal_mutation();

CREATE TRIGGER trg_journal_entry_immutable
  BEFORE UPDATE OR DELETE ON journal_entry
  FOR EACH ROW EXECUTE FUNCTION fn_forbid_journal_mutation();

CREATE OR REPLACE FUNCTION fn_assert_journal_zero_sum(p_txn_id UUID) RETURNS VOID AS $$
DECLARE
  v_sum BIGINT;
  v_cnt INT;
BEGIN
  SELECT COALESCE(SUM(amount), 0), COUNT(*)
    INTO v_sum, v_cnt
    FROM journal_entry
   WHERE txn_id = p_txn_id;

  IF v_cnt < 2 OR v_sum <> 0 THEN
    RAISE EXCEPTION 'journal_txn % violates double-entry invariant (count=%, sum=%)', p_txn_id, v_cnt, v_sum;
  END IF;
END;
$$ LANGUAGE plpgsql;

CREATE OR REPLACE FUNCTION fn_check_journal_txn_zero_sum() RETURNS TRIGGER AS $$
BEGIN
  PERFORM fn_assert_journal_zero_sum(NEW.id);
  RETURN NULL;
END;
$$ LANGUAGE plpgsql;

CREATE OR REPLACE FUNCTION fn_check_journal_entry_zero_sum() RETURNS TRIGGER AS $$
BEGIN
  PERFORM fn_assert_journal_zero_sum(NEW.txn_id);
  RETURN NULL;
END;
$$ LANGUAGE plpgsql;

CREATE CONSTRAINT TRIGGER trg_journal_txn_zero_sum
  AFTER INSERT ON journal_txn
  DEFERRABLE INITIALLY DEFERRED
  FOR EACH ROW EXECUTE FUNCTION fn_check_journal_txn_zero_sum();

CREATE CONSTRAINT TRIGGER trg_journal_entry_zero_sum
  AFTER INSERT ON journal_entry
  DEFERRABLE INITIALLY DEFERRED
  FOR EACH ROW EXECUTE FUNCTION fn_check_journal_entry_zero_sum();

-- 4. Lot sub-ledger (unit-agnostic, UUIDv7 for external API safety + FIFO order)
CREATE TABLE ledger_lot (
  id               UUID   PRIMARY KEY,
  tenant_id        BIGINT NOT NULL,
  customer_id      TEXT   NOT NULL,
  granted          BIGINT NOT NULL CHECK (granted > 0),
  available        BIGINT NOT NULL CHECK (available >= 0),
  held             BIGINT NOT NULL DEFAULT 0 CHECK (held >= 0),
  consumed         BIGINT NOT NULL DEFAULT 0 CHECK (consumed >= 0),
  expired          BIGINT NOT NULL DEFAULT 0 CHECK (expired >= 0),
  refunded         BIGINT NOT NULL DEFAULT 0 CHECK (refunded >= 0),
  paid_minor       BIGINT NOT NULL CHECK (paid_minor >= 0),
  recognized_minor BIGINT NOT NULL DEFAULT 0 CHECK (recognized_minor >= 0),
  refunded_minor   BIGINT NOT NULL DEFAULT 0 CHECK (refunded_minor >= 0),
  expires_at       TIMESTAMPTZ,
  notify_stage     TEXT   NOT NULL DEFAULT 'NONE' CHECK (notify_stage IN ('NONE', 'D30', 'D7', 'D1')),
  source_type      TEXT   NOT NULL CHECK (source_type IN ('SUBSCRIPTION', 'TOPUP', 'PROMO', 'CONTRACT', 'ADJUST')),
  source_ref       TEXT,
  created_at       TIMESTAMPTZ NOT NULL DEFAULT now(),
  CHECK (available + held + consumed + expired + refunded = granted),
  CHECK (recognized_minor + refunded_minor <= paid_minor)
);
CREATE INDEX idx_lot_fifo_active
  ON ledger_lot (tenant_id, customer_id, expires_at NULLS LAST, id)
  WHERE available > 0;
CREATE INDEX idx_lot_expiry_scan
  ON ledger_lot (expires_at, id)
  WHERE available > 0 AND expires_at IS NOT NULL;

-- 5. Reservations and lot holds (lot_hold retained for audit & I8 checks)
CREATE TABLE reservation (
  id          UUID   PRIMARY KEY,
  tenant_id   BIGINT NOT NULL,
  customer_id TEXT   NOT NULL,
  feature     TEXT   NOT NULL,
  idem_key    TEXT   NOT NULL,
  quantity    BIGINT NOT NULL CHECK (quantity > 0),
  price_from  TIMESTAMPTZ NOT NULL,
  unit_price  BIGINT NOT NULL CHECK (unit_price >= 0),
  amount      BIGINT NOT NULL CHECK (amount >= 0),
  committed   BIGINT CHECK (committed IS NULL OR (committed >= 0 AND committed <= amount)),
  status      TEXT   NOT NULL CHECK (status IN ('HELD', 'COMMITTED', 'RELEASED', 'EXPIRED')),
  request_id  TEXT,
  expires_at  TIMESTAMPTZ NOT NULL,
  created_at  TIMESTAMPTZ NOT NULL DEFAULT now(),
  UNIQUE (tenant_id, idem_key)
);
CREATE INDEX idx_reservation_expiring
  ON reservation (expires_at, id)
  WHERE status = 'HELD';

CREATE TABLE lot_hold (
  reservation_id UUID   NOT NULL REFERENCES reservation (id),
  lot_id         UUID   NOT NULL REFERENCES ledger_lot (id),
  hold_order     INT    NOT NULL,
  amount         BIGINT NOT NULL CHECK (amount > 0),
  PRIMARY KEY (reservation_id, lot_id)
);

-- 6. Lot consumption & arrears items
CREATE TABLE lot_consumption (
  id            BIGINT GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
  txn_id        UUID   NOT NULL REFERENCES journal_txn (id),
  lot_id        UUID   NOT NULL REFERENCES ledger_lot (id),
  feature       TEXT   NOT NULL,
  amount        BIGINT NOT NULL CHECK (amount > 0),
  revenue_minor BIGINT NOT NULL CHECK (revenue_minor >= 0),
  occurred_at   TIMESTAMPTZ NOT NULL,
  recognized_at TIMESTAMPTZ NOT NULL DEFAULT now()
);
CREATE INDEX idx_lot_consumption_txn_lot      ON lot_consumption (txn_id, lot_id);
CREATE INDEX idx_lot_consumption_feature_time ON lot_consumption (feature, occurred_at);

CREATE TABLE arrears_item (
  txn_id      UUID   PRIMARY KEY REFERENCES journal_txn (id),
  tenant_id   BIGINT NOT NULL,
  customer_id TEXT   NOT NULL,
  feature     TEXT   NOT NULL,
  amount      BIGINT NOT NULL CHECK (amount > 0),
  settled     BIGINT NOT NULL DEFAULT 0 CHECK (settled >= 0 AND settled <= amount),
  occurred_at TIMESTAMPTZ NOT NULL
);
CREATE INDEX idx_arrears_unsettled
  ON arrears_item (tenant_id, customer_id, txn_id)
  WHERE settled < amount;

-- 7. Versioned fixed price book
CREATE TABLE price_book (
  tenant_id        BIGINT NOT NULL,
  feature          TEXT   NOT NULL,
  credits_per_unit BIGINT NOT NULL CHECK (credits_per_unit >= 0),
  effective_from   TIMESTAMPTZ NOT NULL,
  PRIMARY KEY (tenant_id, feature, effective_from)
);

-- 8. Idempotency records (30-day retention)
CREATE TABLE idempotency_record (
  tenant_id    BIGINT NOT NULL,
  key          TEXT   NOT NULL,
  endpoint     TEXT   NOT NULL,
  request_hash BYTEA  NOT NULL,
  http_status  INT,
  response     JSONB,
  created_at   TIMESTAMPTZ NOT NULL DEFAULT now(),
  PRIMARY KEY (tenant_id, key)
);
CREATE INDEX idx_idempotency_created ON idempotency_record (created_at);

-- 9. Outbox for reliable outbound notifications
CREATE TABLE outbox (
  id              BIGINT GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
  tenant_id       BIGINT NOT NULL,
  topic           TEXT   NOT NULL,
  payload         JSONB  NOT NULL,
  status          TEXT   NOT NULL DEFAULT 'PENDING' CHECK (status IN ('PENDING', 'SENT', 'DEAD')),
  attempt_count   INT    NOT NULL DEFAULT 0,
  next_attempt_at TIMESTAMPTZ NOT NULL DEFAULT now(),
  created_at      TIMESTAMPTZ NOT NULL DEFAULT now(),
  sent_at         TIMESTAMPTZ
);
CREATE INDEX idx_outbox_pending
  ON outbox (next_attempt_at, id)
  WHERE status = 'PENDING';
