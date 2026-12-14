export type PricingRuleType =
  | "FIXED_PER_REQUEST"
  | "QUANTITY_X_UNIT"
  | "MODEL_TOKEN_RATES";

export type CostSource = "REPORTED" | "COMPUTED" | "UNPRICED";

export interface UsageNode {
  node?: string;
  model: string;
  inputTokens?: number;
  outputTokens?: number;
  cacheReadTokens?: number;
  cacheWriteTokens?: number;
  costUsd?: string;
}

export interface RatedNodeResponse {
  node: string | null;
  model: string;
  credits: string;
  costUsd: string;
  costSource: CostSource;
  modelPriceVersion: string | null;
}

export interface RateRequest {
  feature: string;
  quantity?: number;
  usage?: UsageNode[];
  occurredAt?: string;
}

export interface RateResponse {
  feature: string;
  rule: PricingRuleType;
  credits: string;
  priceVersion: string;
  costUsd: string;
  unpricedCalls: number;
  nodes: RatedNodeResponse[];
}

export interface UsageReportRequest {
  customerId: string;
  feature: string;
  requestId?: string;
  memberId?: string;
  tags?: Record<string, string>;
  quantity?: number;
  usage?: UsageNode[];
  occurredAt?: string;
}

export interface UsageReportResponse {
  usageEventId: string;
  requestId: string | null;
  feature: string;
  rule: PricingRuleType;
  credits: string;
  priceVersion: string;
  estRevenueMinor: number;
  costUsd: string;
  unpricedCalls: number;
  nodes: RatedNodeResponse[];
}

export interface LlmUsageItem {
  sourceEventId: string;
  requestId?: string;
  customerId?: string;
  memberId?: string;
  feature?: string;
  node?: string;
  tags?: Record<string, string>;
  model: string;
  inputTokens?: number;
  outputTokens?: number;
  cacheReadTokens?: number;
  cacheWriteTokens?: number;
  costUsd?: string;
  occurredAt?: string;
}

export interface LlmUsageBatchResponse {
  accepted: number;
  duplicates: number;
  totalCostUsd: string;
  unpricedCalls: number;
}

export interface RevenueEventItem {
  sourceEventId: string;
  requestId?: string;
  customerId: string;
  planCode?: string;
  feature: string;
  credits: string;
  estRevenueMinor: number;
  occurredAt: string;
}

export interface RevenueEventBatchResponse {
  accepted: number;
  duplicates: number;
}

export interface CustomerUpsertRequest {
  planCode?: string;
  shortfallPolicy?: "BLOCK" | "ALLOW_UP_TO";
  arrearsLimit?: string;
  settlementMethod?: "NEXT_GRANT" | "PERIOD_CHARGE" | "MANUAL";
}

export interface CustomerResponse {
  customerId: string;
  planCode: string | null;
  shortfallPolicy: string | null;
  arrearsLimit: string | null;
  settlementMethod: string | null;
}

export interface MarginQueryParams {
  from: string;
  to: string;
  group?: "feature" | "customer" | "plan" | "node" | `tag:${string}`;
  feature?: string;
  customerId?: string;
  memberId?: string;
}

export interface MarginRowResponse {
  groupKey: string;
  requests: number;
  llmCalls: number;
  credits: string;
  estRevenueMinor: number | null;
  costUsd: string;
  unpricedCalls: number;
  /** LLM cost in tenant-currency minor units as a decimal string (fractions allowed); null if any priced call has no rate. */
  costMinor: string | null;
  /** estRevenueMinor - costMinor as a decimal string; null when either side is unknown. */
  marginMinor: string | null;
  /** Priced LLM calls with no display exchange rate in effect when they occurred. */
  unconvertedCalls: number;
}

export interface DisplayExchangeRate {
  /** Tenant-currency minor units per 1 USD, as a decimal string. */
  minorPerUsd: string;
  effectiveFrom: string;
}

export interface MarginQueryResponse {
  groupBy: string;
  from: string;
  to: string;
  rows: MarginRowResponse[];
  /** Display exchange rates used for the range, oldest first. */
  displayExchangeRates: DisplayExchangeRate[];
}

export interface QueuedUsageJob {
  idempotencyKey: string;
  payload: UsageReportRequest;
}

export interface UsageQueue {
  enqueue(job: QueuedUsageJob): void;
  size(): number;
  flush(): Promise<void>;
  close(): Promise<void>;
}

export class HantollyError extends Error {
  readonly status: number;
  readonly code: string;
  readonly type?: string;
  readonly title?: string;
  readonly instance?: string;
  readonly details: Record<string, unknown>;
  readonly requestId?: string;

  constructor(
    status: number,
    code: string,
    message: string,
    details: Record<string, unknown> = {},
    problem?: { type?: string; title?: string; instance?: string; requestId?: string },
  ) {
    super(message);
    this.name = "HantollyError";
    this.status = status;
    this.code = code;
    this.details = details;
    this.type = problem?.type;
    this.title = problem?.title;
    this.instance = problem?.instance;
    this.requestId = problem?.requestId;
  }
}
