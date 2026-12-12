-- Phase 1 Core: Metering -> Pricing Rules -> LLM Cost (USD) -> Margin
-- Additive migration preserving all V1 ledger tables and constraints.

-- 1. Evolve price_book to support all three versioned pricing rules
ALTER TABLE price_book
  ADD COLUMN rule_type TEXT NOT NULL DEFAULT 'QUANTITY_X_UNIT'
    CHECK (rule_type IN ('FIXED_PER_REQUEST', 'QUANTITY_X_UNIT', 'MODEL_TOKEN_RATES')),
  ADD COLUMN rule_config JSONB NOT NULL DEFAULT '{}'::jsonb;

-- 2. Tenant plans (used for average revenue estimation and Phase 2 policy defaults)
CREATE TABLE plan (
  tenant_id                UUID           NOT NULL,
  code                     TEXT           NOT NULL,
  unit_amount_minor        BIGINT         NOT NULL CHECK (unit_amount_minor >= 0),
  unit_credits             BIGINT         NOT NULL CHECK (unit_credits > 0),
  minor_per_credit         NUMERIC(18,6)  CHECK (minor_per_credit IS NULL OR minor_per_credit >= 0),
  expiry_policy            TEXT           NOT NULL DEFAULT 'NEVER'
    CHECK (expiry_policy IN ('FIXED_DAYS', 'PERIOD_END', 'NEVER')),
  expiry_days              INT            CHECK (expiry_days IS NULL OR expiry_days > 0),
  shortfall_policy         TEXT           NOT NULL DEFAULT 'BLOCK'
    CHECK (shortfall_policy IN ('BLOCK', 'ALLOW_UP_TO')),
  arrears_limit            BIGINT         NOT NULL DEFAULT 0 CHECK (arrears_limit >= 0),
  settlement_method        TEXT           NOT NULL DEFAULT 'NEXT_GRANT'
    CHECK (settlement_method IN ('NEXT_GRANT', 'PERIOD_CHARGE', 'MANUAL')),
  overage_minor_per_credit NUMERIC(18,6)  CHECK (overage_minor_per_credit IS NULL OR overage_minor_per_credit >= 0),
  created_at               TIMESTAMPTZ    NOT NULL DEFAULT now(),
  updated_at               TIMESTAMPTZ    NOT NULL DEFAULT now(),
  PRIMARY KEY (tenant_id, code)
);

-- 3. Customer registry with plan assignment and per-customer policy overrides
CREATE TABLE customer (
  tenant_id         UUID        NOT NULL,
  customer_id       TEXT        NOT NULL,
  plan_code         TEXT,
  shortfall_policy  TEXT        CHECK (shortfall_policy IS NULL OR shortfall_policy IN ('BLOCK', 'ALLOW_UP_TO')),
  arrears_limit     BIGINT      CHECK (arrears_limit IS NULL OR arrears_limit >= 0),
  settlement_method TEXT        CHECK (settlement_method IS NULL OR settlement_method IN ('NEXT_GRANT', 'PERIOD_CHARGE', 'MANUAL')),
  created_at        TIMESTAMPTZ NOT NULL DEFAULT now(),
  updated_at        TIMESTAMPTZ NOT NULL DEFAULT now(),
  PRIMARY KEY (tenant_id, customer_id),
  FOREIGN KEY (tenant_id, plan_code) REFERENCES plan (tenant_id, code)
);
CREATE INDEX idx_customer_tenant_plan ON customer (tenant_id, plan_code) WHERE plan_code IS NOT NULL;

-- 4. Tenant-managed versioned LLM provider cost catalog (USD micro-dollars per 1M tokens)
CREATE TABLE model_price_book (
  tenant_id                  UUID        NOT NULL,
  model                      TEXT        NOT NULL,
  input_usd_micro_per_1m     BIGINT      NOT NULL CHECK (input_usd_micro_per_1m >= 0),
  output_usd_micro_per_1m    BIGINT      NOT NULL CHECK (output_usd_micro_per_1m >= 0),
  cache_read_usd_micro_per_1m BIGINT     NOT NULL DEFAULT 0 CHECK (cache_read_usd_micro_per_1m >= 0),
  cache_write_usd_micro_per_1m BIGINT    NOT NULL DEFAULT 0 CHECK (cache_write_usd_micro_per_1m >= 0),
  effective_from             TIMESTAMPTZ NOT NULL,
  PRIMARY KEY (tenant_id, model, effective_from)
);

-- 5. Request-level metering & rating record (UUIDv7 external ID; exact-once via idempotency_key)
CREATE TABLE usage_event (
  id                   UUID        PRIMARY KEY,
  tenant_id            UUID        NOT NULL,
  idempotency_key      TEXT        NOT NULL,
  request_id           TEXT,
  customer_id          TEXT        NOT NULL,
  feature              TEXT        NOT NULL,
  member_id            TEXT,
  tags                 JSONB       NOT NULL DEFAULT '{}'::jsonb,
  quantity             BIGINT      CHECK (quantity IS NULL OR quantity >= 0),
  price_rule_type      TEXT        NOT NULL
    CHECK (price_rule_type IN ('FIXED_PER_REQUEST', 'QUANTITY_X_UNIT', 'MODEL_TOKEN_RATES')),
  price_effective_from TIMESTAMPTZ NOT NULL,
  rated_credits        BIGINT      NOT NULL CHECK (rated_credits >= 0),
  est_revenue_minor    BIGINT      NOT NULL DEFAULT 0 CHECK (est_revenue_minor >= 0),
  total_cost_usd_micro BIGINT      NOT NULL DEFAULT 0 CHECK (total_cost_usd_micro >= 0),
  unpriced_calls       INT         NOT NULL DEFAULT 0 CHECK (unpriced_calls >= 0),
  occurred_at          TIMESTAMPTZ NOT NULL,
  created_at           TIMESTAMPTZ NOT NULL DEFAULT now(),
  UNIQUE (tenant_id, idempotency_key)
);
CREATE INDEX idx_usage_event_tenant_occurred  ON usage_event (tenant_id, occurred_at);
CREATE INDEX idx_usage_event_tenant_customer  ON usage_event (tenant_id, customer_id, occurred_at);
CREATE INDEX idx_usage_event_tenant_feature   ON usage_event (tenant_id, feature, occurred_at);
CREATE INDEX idx_usage_event_tenant_request   ON usage_event (tenant_id, request_id) WHERE request_id IS NOT NULL;
CREATE INDEX idx_usage_event_tenant_member    ON usage_event (tenant_id, member_id, occurred_at) WHERE member_id IS NOT NULL;
CREATE INDEX idx_usage_event_tags             ON usage_event USING GIN (tags);

-- 6. Node/call-level LLM token & USD cost record (internal high-frequency IDENTITY PK)
CREATE TABLE llm_usage (
  id                         BIGINT GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
  tenant_id                  UUID        NOT NULL,
  source_event_id            TEXT        NOT NULL,
  usage_event_id             UUID        REFERENCES usage_event (id),
  request_id                 TEXT,
  customer_id                TEXT,
  member_id                  TEXT,
  feature                    TEXT,
  node                       TEXT,
  tags                       JSONB       NOT NULL DEFAULT '{}'::jsonb,
  model                      TEXT        NOT NULL,
  input_tokens               BIGINT      NOT NULL DEFAULT 0 CHECK (input_tokens >= 0),
  output_tokens              BIGINT      NOT NULL DEFAULT 0 CHECK (output_tokens >= 0),
  cache_read_tokens          BIGINT      NOT NULL DEFAULT 0 CHECK (cache_read_tokens >= 0),
  cache_write_tokens         BIGINT      NOT NULL DEFAULT 0 CHECK (cache_write_tokens >= 0),
  rated_credits              BIGINT      NOT NULL DEFAULT 0 CHECK (rated_credits >= 0),
  model_price_effective_from TIMESTAMPTZ,
  cost_usd_micro             BIGINT      NOT NULL CHECK (cost_usd_micro >= 0),
  cost_source                TEXT        NOT NULL CHECK (cost_source IN ('REPORTED', 'COMPUTED', 'UNPRICED')),
  occurred_at                TIMESTAMPTZ NOT NULL,
  created_at                 TIMESTAMPTZ NOT NULL DEFAULT now(),
  UNIQUE (tenant_id, source_event_id)
);
CREATE INDEX idx_llm_usage_tenant_occurred ON llm_usage (tenant_id, occurred_at);
CREATE INDEX idx_llm_usage_tenant_feature  ON llm_usage (tenant_id, feature, node, occurred_at);
CREATE INDEX idx_llm_usage_usage_event     ON llm_usage (usage_event_id) WHERE usage_event_id IS NOT NULL;
CREATE INDEX idx_llm_usage_tenant_request  ON llm_usage (tenant_id, request_id) WHERE request_id IS NOT NULL;

-- 7. Self-ledger actual deduction / revenue calibration events
CREATE TABLE revenue_event (
  id                BIGINT GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
  tenant_id         UUID        NOT NULL,
  source_event_id   TEXT        NOT NULL,
  request_id        TEXT,
  customer_id       TEXT        NOT NULL,
  plan_code         TEXT,
  feature           TEXT        NOT NULL,
  credits           BIGINT      NOT NULL CHECK (credits >= 0),
  est_revenue_minor BIGINT      NOT NULL CHECK (est_revenue_minor >= 0),
  occurred_at       TIMESTAMPTZ NOT NULL,
  created_at        TIMESTAMPTZ NOT NULL DEFAULT now(),
  UNIQUE (tenant_id, source_event_id)
);
CREATE INDEX idx_revenue_event_tenant_occurred ON revenue_event (tenant_id, occurred_at);
CREATE INDEX idx_revenue_event_tenant_request  ON revenue_event (tenant_id, request_id) WHERE request_id IS NOT NULL;
