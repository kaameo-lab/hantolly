-- Tenant-set, versioned USD -> tenant-currency rate used only to display margin (ADR-0007).
-- Recorded LLM cost stays in USD; this rate is never written onto usage rows.
CREATE TABLE display_exchange_rate (
  tenant_id      UUID           NOT NULL,
  effective_from TIMESTAMPTZ    NOT NULL,
  minor_per_usd  NUMERIC(20, 6) NOT NULL CHECK (minor_per_usd > 0),
  PRIMARY KEY (tenant_id, effective_from)
);
