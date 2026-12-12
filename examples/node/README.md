# Node.js / TypeScript Walkthrough

End-to-end example demonstrating how a Node.js backend integrates with Hantolly Phase 1 Core without wrapping LLM calls:

1. Configures a plan (`personal`), a versioned `MODEL_TOKEN_RATES` rule for `report.generate`, and USD provider model prices (`small-model`, `large-model`).
2. Assigns `user_kim` to `personal`, collects multi-node LLM token usage (`planner`, `writer`, `reviewer`) via `hantolly.meter(...)`, and reports it idempotently to `POST /api/v1/usage`.
3. Queries `GET /api/v1/margin?group=node` to inspect per-node credits, estimated revenue, and USD cost.

## Run (Node 22.18+ / 24+)

```bash
HANTOLLY_URL=http://localhost:8080 \
HANTOLLY_ADMIN_KEY=ht_live_admin_... \
HANTOLLY_SERVER_KEY=ht_live_server_... \
node examples/node/walkthrough.ts
```
