import assert from "node:assert/strict";
import http from "node:http";
import test from "node:test";
import { Hantolly, HantollyError, MemoryQueue } from "../src/index.ts";

interface CapturedRequest {
  method: string;
  url: string;
  headers: http.IncomingHttpHeaders;
  body: unknown;
}

async function withMockServer(
  handler: (req: CapturedRequest, res: http.ServerResponse, attempt: number) => void,
  fn: (baseUrl: string, captured: CapturedRequest[]) => Promise<void>,
): Promise<void> {
  const captured: CapturedRequest[] = [];
  let count = 0;

  const server = http.createServer((req, res) => {
    const chunks: Buffer[] = [];
    req.on("data", (chunk: Buffer) => chunks.push(chunk));
    req.on("end", () => {
      const raw = Buffer.concat(chunks).toString("utf8");
      const entry: CapturedRequest = {
        method: req.method ?? "GET",
        url: req.url ?? "/",
        headers: req.headers,
        body: raw.length > 0 ? JSON.parse(raw) : undefined,
      };
      captured.push(entry);
      count++;
      handler(entry, res, count);
    });
  });

  await new Promise<void>((resolve) => server.listen(0, "127.0.0.1", resolve));
  const addr = server.address();
  assert(addr && typeof addr === "object");
  const baseUrl = `http://127.0.0.1:${addr.port}`;

  try {
    await fn(baseUrl, captured);
  } finally {
    await new Promise<void>((resolve) => server.close(() => resolve()));
  }
}

test("LangGraph callback collects multi-node token usage and reports with Idempotency-Key", async () => {
  await withMockServer(
    (_req, res) => {
      res.writeHead(200, { "Content-Type": "application/json" });
      res.end(
        JSON.stringify({
          usageEventId: "01950000-0000-7000-8000-000000000001",
          requestId: "req_lg_1",
          feature: "report.generate",
          rule: "MODEL_TOKEN_RATES",
          credits: "18.77",
          priceVersion: "2027-01-01T00:00:00Z",
          estRevenueMinor: 187,
          costUsd: "0.0765",
          unpricedCalls: 0,
          nodes: [],
        }),
      );
    },
    async (baseUrl, captured) => {
      const hantolly = new Hantolly({ baseUrl, apiKey: "ht_live_test" });
      const meter = hantolly.meter({
        customerId: "user_kim",
        feature: "report.generate",
        requestId: "req_lg_1",
        idempotencyKey: "idem_lg_1",
        memberId: "emp_42",
        tags: { project: "q1-report" },
      });

      // Simulate LangGraph planner node (OpenAI-style usage_metadata)
      meter.callback.handleChatModelStart(
        { kwargs: { model: "small-model" } },
        [],
        "run-1",
        undefined,
        undefined,
        undefined,
        { langgraph_node: "planner" },
      );
      meter.callback.handleLLMEnd(
        {
          generations: [
            [
              {
                message: {
                  response_metadata: { model_name: "small-model" },
                  usage_metadata: {
                    input_tokens: 1200,
                    output_tokens: 300,
                    input_token_details: { cache_read: 200 },
                  },
                },
              },
            ],
          ],
        },
        "run-1",
      );

      // Simulate LangGraph writer node (Anthropic-style llmOutput.usage)
      meter.callback.handleLLMStart(
        { kwargs: { model: "large-model" } },
        [],
        "run-2",
        undefined,
        undefined,
        undefined,
        { langgraph_node: "writer" },
      );
      meter.callback.handleLLMEnd(
        {
          llmOutput: {
            model_name: "large-model",
            usage: {
              input_tokens: 8000,
              output_tokens: 3500,
              cache_read_input_tokens: 1000,
              cache_creation_input_tokens: 500,
            },
          },
        },
        "run-2",
      );

      const response = await meter.report();
      assert.equal(response.credits, "18.77");
      assert.equal(captured.length, 1);
      assert.equal(captured[0]?.url, "/api/v1/usage");
      assert.equal(captured[0]?.headers["idempotency-key"], "idem_lg_1");
      assert.equal(captured[0]?.headers.authorization, "Bearer ht_live_test");

      const body = captured[0]?.body as { usage: Array<Record<string, unknown>> };
      assert.deepEqual(body.usage, [
        {
          node: "planner",
          model: "small-model",
          inputTokens: 1200,
          outputTokens: 300,
          cacheReadTokens: 200,
          cacheWriteTokens: 0,
        },
        {
          node: "writer",
          model: "large-model",
          inputTokens: 8000,
          outputTokens: 3500,
          cacheReadTokens: 1000,
          cacheWriteTokens: 500,
        },
      ]);
    },
  );
});

test("MemoryQueue retries transient 503 preserving identical Idempotency-Key", async () => {
  await withMockServer(
    (_req, res, attempt) => {
      if (attempt < 3) {
        res.writeHead(503, { "Content-Type": "application/json" });
        res.end(JSON.stringify({ code: "SERVICE_UNAVAILABLE", message: "try again" }));
        return;
      }
      res.writeHead(200, { "Content-Type": "application/json" });
      res.end(
        JSON.stringify({
          usageEventId: "01950000-0000-7000-8000-000000000002",
          requestId: "req_retry_1",
          feature: "doc.summary",
          rule: "FIXED_PER_REQUEST",
          credits: "10",
          priceVersion: "2027-01-01T00:00:00Z",
          estRevenueMinor: 100,
          costUsd: "0",
          unpricedCalls: 0,
          nodes: [],
        }),
      );
    },
    async (baseUrl, captured) => {
      const queue = new MemoryQueue({ maxRetries: 3, baseDelayMs: 10 });
      const client = new Hantolly({ baseUrl, apiKey: "ht_live_test", queue });
      queue.bindSender(async (job) => {
        await client.reportUsage(job.payload, job.idempotencyKey);
      });

      const meter = client.meter({
        customerId: "user_kim",
        feature: "doc.summary",
        requestId: "req_retry_1",
        idempotencyKey: "idem_retry_1",
      });
      meter.end();
      await client.close();

      assert.equal(captured.length, 3);
      assert.deepEqual(
        captured.map((c) => c.headers["idempotency-key"]),
        ["idem_retry_1", "idem_retry_1", "idem_retry_1"],
      );
    },
  );
});

test("queryMargin formats parameters and HantollyError surfaces server error codes", async () => {
  await withMockServer(
    (req, res) => {
      if (req.url.startsWith("/api/v1/margin")) {
        res.writeHead(200, { "Content-Type": "application/json" });
        res.end(
          JSON.stringify({
            groupBy: "tag:project",
            from: "2027-01-01T00:00:00Z",
            to: "2027-02-01T00:00:00Z",
            rows: [],
          }),
        );
        return;
      }
      res.writeHead(409, { "Content-Type": "application/problem+json" });
      res.end(
        JSON.stringify({
          type: "https://hantolly.com/errors/idempotency-conflict",
          title: "Idempotency Conflict",
          status: 409,
          detail: "payload mismatch",
          instance: "/api/v1/usage",
          code: "IDEMPOTENCY_CONFLICT",
          details: {},
        }),
      );
    },
    async (baseUrl, captured) => {
      const client = new Hantolly({ baseUrl, apiKey: "ht_live_test" });
      const margin = await client.queryMargin({
        from: "2027-01-01T00:00:00Z",
        to: "2027-02-01T00:00:00Z",
        group: "tag:project",
        customerId: "user_kim",
      });
      assert.equal(margin.groupBy, "tag:project");
      assert.match(captured[0]?.url ?? "", /group=tag%3Aproject/);
      assert.match(captured[0]?.url ?? "", /customer_id=user_kim/);

      await assert.rejects(
        () =>
          client.reportUsage(
            { customerId: "user_kim", feature: "doc.summary" },
            "idem_conflict",
          ),
        (err: unknown) =>
          err instanceof HantollyError &&
          err.status === 409 &&
          err.code === "IDEMPOTENCY_CONFLICT" &&
          err.message === "payload mismatch" &&
          err.type === "https://hantolly.com/errors/idempotency-conflict",
      );
    },
  );
});
