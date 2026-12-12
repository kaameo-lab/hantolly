/**
 * End-to-end Node.js walkthrough using @hantolly/sdk without wrapping LLM calls.
 *
 * Run against a local Hantolly API server:
 *   HANTOLLY_URL=http://localhost:8080 \
 *   HANTOLLY_ADMIN_KEY=ht_live_admin_... \
 *   HANTOLLY_SERVER_KEY=ht_live_server_... \
 *   node examples/node/walkthrough.ts
 */
import { Hantolly } from "../../sdk-typescript/src/index.ts";

const baseUrl = process.env.HANTOLLY_URL ?? "http://localhost:8080";
const adminKey = process.env.HANTOLLY_ADMIN_KEY;
const serverKey = process.env.HANTOLLY_SERVER_KEY;

if (!adminKey || !serverKey) {
  console.error("Set HANTOLLY_ADMIN_KEY and HANTOLLY_SERVER_KEY before running.");
  process.exit(1);
}

async function adminPut(path: string, body: unknown): Promise<void> {
  const res = await fetch(`${baseUrl}${path}`, {
    method: "PUT",
    headers: {
      Authorization: `Bearer ${adminKey}`,
      "Content-Type": "application/json",
    },
    body: JSON.stringify(body),
  });
  if (!res.ok) {
    throw new Error(`ADMIN PUT ${path} failed (${res.status}): ${await res.text()}`);
  }
}

// 1. Configure plan, pricing rules, and LLM provider USD cost catalog (one-time admin setup)
await adminPut("/api/v1/plans/personal", {
  unitAmountMinor: 9900,
  unitCredits: "1000",
});

await adminPut("/api/v1/price-books/report.generate", {
  rule: "MODEL_TOKEN_RATES",
  rates: {
    "small-model": { input: "0.0001", output: "0.0005" },
    "large-model": { input: "0.0005", output: "0.004" },
  },
  effectiveFrom: "2027-01-01T00:00:00Z",
});

await adminPut("/api/v1/model-price-books/small-model", {
  inputUsdPer1m: "0.15",
  outputUsdPer1m: "0.6",
  effectiveFrom: "2027-01-01T00:00:00Z",
});

await adminPut("/api/v1/model-price-books/large-model", {
  inputUsdPer1m: "3",
  outputUsdPer1m: "15",
  effectiveFrom: "2027-01-01T00:00:00Z",
});

// 2. Runtime metering at request boundaries (never wraps LLM calls)
const hantolly = new Hantolly({ baseUrl, apiKey: serverKey });

await hantolly.upsertCustomer("user_kim", { planCode: "personal" });

const meter = hantolly.meter({
  customerId: "user_kim",
  feature: "report.generate",
  requestId: "req_demo_001",
  idempotencyKey: "req_demo_001",
  memberId: "emp_42",
  tags: { project: "q1-report" },
});

// Pass meter.callback into LangChain/LangGraph invoke({ callbacks: [meter.callback] }),
// or call meter.record() directly with raw SDK usage metadata:
meter.record({ node: "planner", model: "small-model", inputTokens: 1200, outputTokens: 300 });
meter.record({ node: "writer", model: "large-model", inputTokens: 8000, outputTokens: 3500 });
meter.record({ node: "reviewer", model: "small-model", inputTokens: 4000, outputTokens: 200 });

const report = await meter.report();
console.log("Rated usage:", {
  credits: report.credits,
  estRevenueMinor: report.estRevenueMinor,
  costUsd: report.costUsd,
  unpricedCalls: report.unpricedCalls,
});

// 3. Query node-level margin breakdown
const nodeMargin = await hantolly.queryMargin({
  from: "2026-01-01T00:00:00Z",
  to: "2028-01-01T00:00:00Z",
  group: "node",
  feature: "report.generate",
});
console.log("Margin by node:", JSON.stringify(nodeMargin.rows, null, 2));

await hantolly.close();
