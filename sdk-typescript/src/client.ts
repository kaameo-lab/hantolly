import { randomUUID } from "node:crypto";
import { HantollyLangChainCallback } from "./langchain.ts";
import { MemoryQueue } from "./queue.ts";
import {
  type CustomerResponse,
  type CustomerUpsertRequest,
  HantollyError,
  type LlmUsageBatchResponse,
  type LlmUsageItem,
  type MarginQueryParams,
  type MarginQueryResponse,
  type RateRequest,
  type RateResponse,
  type RevenueEventBatchResponse,
  type RevenueEventItem,
  type UsageNode,
  type UsageQueue,
  type UsageReportRequest,
  type UsageReportResponse,
} from "./types.ts";

export interface HantollyOptions {
  baseUrl: string;
  apiKey: string;
  queue?: UsageQueue;
  timeoutMs?: number;
  fetch?: typeof globalThis.fetch;
}

export interface MeterOptions {
  customerId: string;
  feature: string;
  idempotencyKey?: string;
  requestId?: string;
  memberId?: string;
  tags?: Record<string, string>;
  quantity?: number;
}

export class RequestMeter {
  readonly callback: HantollyLangChainCallback;
  private readonly nodes: UsageNode[] = [];
  private readonly options: MeterOptions;
  private readonly idempotencyKey: string;
  private readonly client: Hantolly;
  private quantity?: number;

  constructor(client: Hantolly, options: MeterOptions) {
    this.client = client;
    this.options = options;
    this.quantity = options.quantity;
    this.idempotencyKey = options.idempotencyKey ?? options.requestId ?? randomUUID();
    this.callback = new HantollyLangChainCallback((node) => this.record(node));
  }

  record(node: UsageNode): void {
    this.nodes.push(node);
  }

  setQuantity(quantity: number): void {
    this.quantity = quantity;
  }

  snapshot(): UsageReportRequest {
    return {
      customerId: this.options.customerId,
      feature: this.options.feature,
      requestId: this.options.requestId,
      memberId: this.options.memberId,
      tags: this.options.tags,
      quantity: this.quantity,
      usage: [...this.nodes],
      occurredAt: new Date().toISOString(),
    };
  }

  /**
   * Synchronously reports collected usage to POST /api/v1/usage and returns rated credits & USD cost.
   */
  report(): Promise<UsageReportResponse> {
    return this.client.reportUsage(this.snapshot(), this.idempotencyKey);
  }

  /**
   * Non-blocking fire-and-forget enqueue onto the configured UsageQueue (Sentry-style path).
   */
  end(): void {
    this.client.enqueueUsage(this.snapshot(), this.idempotencyKey);
  }
}

export class Hantolly {
  private readonly baseUrl: string;
  private readonly apiKey: string;
  private readonly timeoutMs: number;
  private readonly fetchImpl: typeof globalThis.fetch;
  private readonly queue: UsageQueue;

  constructor(options: HantollyOptions) {
    this.baseUrl = options.baseUrl.replace(/\/+$/, "");
    this.apiKey = options.apiKey;
    this.timeoutMs = options.timeoutMs ?? 5_000;
    this.fetchImpl = options.fetch ?? globalThis.fetch;

    if (options.queue) {
      this.queue = options.queue;
    } else {
      const memQueue = new MemoryQueue();
      memQueue.bindSender(async (job) => {
        await this.reportUsage(job.payload, job.idempotencyKey);
      });
      this.queue = memQueue;
    }
  }

  meter(options: MeterOptions): RequestMeter {
    return new RequestMeter(this, options);
  }

  enqueueUsage(payload: UsageReportRequest, idempotencyKey: string = payload.requestId ?? randomUUID()): void {
    this.queue.enqueue({ idempotencyKey, payload });
  }

  flush(): Promise<void> {
    return this.queue.flush();
  }

  close(): Promise<void> {
    return this.queue.close();
  }

  upsertCustomer(customerId: string, body: CustomerUpsertRequest): Promise<CustomerResponse> {
    return this.request<CustomerResponse>("PUT", `/api/v1/customers/${encodeURIComponent(customerId)}`, body);
  }

  rate(body: RateRequest): Promise<RateResponse> {
    return this.request<RateResponse>("POST", "/api/v1/rate", body);
  }

  reportUsage(body: UsageReportRequest, idempotencyKey: string): Promise<UsageReportResponse> {
    return this.request<UsageReportResponse>("POST", "/api/v1/usage", body, idempotencyKey);
  }

  reportLlmUsage(events: LlmUsageItem[], idempotencyKey: string = randomUUID()): Promise<LlmUsageBatchResponse> {
    return this.request<LlmUsageBatchResponse>("POST", "/api/v1/llm-usage", { events }, idempotencyKey);
  }

  reportRevenueEvents(
    events: RevenueEventItem[],
    idempotencyKey: string = randomUUID(),
  ): Promise<RevenueEventBatchResponse> {
    return this.request<RevenueEventBatchResponse>("POST", "/api/v1/revenue-events", { events }, idempotencyKey);
  }

  queryMargin(params: MarginQueryParams): Promise<MarginQueryResponse> {
    const qs = new URLSearchParams({
      from: params.from,
      to: params.to,
      group: params.group ?? "feature",
    });
    if (params.feature) qs.set("feature", params.feature);
    if (params.customerId) qs.set("customer_id", params.customerId);
    if (params.memberId) qs.set("member_id", params.memberId);
    return this.request<MarginQueryResponse>("GET", `/api/v1/margin?${qs.toString()}`);
  }

  private async request<T>(
    method: string,
    path: string,
    body?: unknown,
    idempotencyKey?: string,
  ): Promise<T> {
    const controller = new AbortController();
    const timer = setTimeout(() => controller.abort(), this.timeoutMs);
    const headers: Record<string, string> = {
      Authorization: `Bearer ${this.apiKey}`,
      Accept: "application/json",
    };
    if (body !== undefined) {
      headers["Content-Type"] = "application/json";
    }
    if (idempotencyKey) {
      headers["Idempotency-Key"] = idempotencyKey;
    }

    try {
      const res = await this.fetchImpl(`${this.baseUrl}${path}`, {
        method,
        headers,
        body: body !== undefined ? JSON.stringify(body) : undefined,
        signal: controller.signal,
      });

      const text = await res.text();
      if (!res.ok) {
        let code = "HTTP_ERROR";
        let message = `HTTP ${res.status}`;
        let details: Record<string, unknown> = {};
        let problem: { type?: string; title?: string; instance?: string; requestId?: string } | undefined;
        try {
          const errJson = JSON.parse(text) as {
            type?: string;
            title?: string;
            detail?: string;
            instance?: string;
            code?: string;
            message?: string;
            details?: Record<string, unknown>;
            requestId?: string;
          };
          if (errJson.code) code = errJson.code;
          if (errJson.detail) {
            message = errJson.detail;
          } else if (errJson.message) {
            message = errJson.message;
          } else if (errJson.title) {
            message = errJson.title;
          }
          if (errJson.details) details = errJson.details;
          problem = {
            type: errJson.type,
            title: errJson.title,
            instance: errJson.instance,
            requestId: errJson.requestId,
          };
        } catch {
          if (text) message = text;
        }
        throw new HantollyError(res.status, code, message, details, problem);
      }

      return JSON.parse(text) as T;
    } finally {
      clearTimeout(timer);
    }
  }
}
