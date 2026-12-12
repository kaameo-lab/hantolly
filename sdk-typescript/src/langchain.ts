import type { UsageNode } from "./types.ts";

interface RunContext {
  node?: string;
  model?: string;
}

/**
 * Minimal structural typing for LangChain / LangGraph BaseCallbackHandler hooks
 * so @hantolly/sdk requires zero runtime dependencies on @langchain/core.
 */
export interface LangChainSerialized {
  id?: string[];
  kwargs?: Record<string, unknown>;
}

export interface LangChainLlmOutput {
  llmOutput?: Record<string, unknown>;
  generations?: Array<Array<Record<string, unknown>>>;
}

/**
 * LangChain / LangGraph callback handler that observes node names and token usage
 * without wrapping or intercepting LLM calls.
 */
export class HantollyLangChainCallback {
  readonly name = "HantollyLangChainCallback";
  private readonly runs = new Map<string, RunContext>();
  private readonly onRecord: (node: UsageNode) => void;

  constructor(onRecord: (node: UsageNode) => void) {
    this.onRecord = onRecord;
  }

  handleLLMStart(
    llm: LangChainSerialized,
    _prompts: string[],
    runId: string,
    _parentRunId?: string,
    extraParams?: Record<string, unknown>,
    _tags?: string[],
    metadata?: Record<string, unknown>,
  ): void {
    const node =
      asString(metadata?.langgraph_node) ??
      asString(metadata?.node) ??
      asString(extraParams?.node);
    const model =
      asString(metadata?.ls_model_name) ??
      asString(llm.kwargs?.model) ??
      asString(llm.kwargs?.modelName) ??
      asString(llm.kwargs?.model_name);

    this.runs.set(runId, { node, model });
  }

  handleChatModelStart(
    llm: LangChainSerialized,
    _messages: unknown[],
    runId: string,
    parentRunId?: string,
    extraParams?: Record<string, unknown>,
    tags?: string[],
    metadata?: Record<string, unknown>,
  ): void {
    this.handleLLMStart(llm, [], runId, parentRunId, extraParams, tags, metadata);
  }

  handleLLMEnd(output: LangChainLlmOutput, runId: string): void {
    const ctx = this.runs.get(runId);
    this.runs.delete(runId);

    const firstGen = output.generations?.[0]?.[0];
    const message = asRecord(firstGen?.message);
    const responseMetadata =
      asRecord(message?.response_metadata) ??
      asRecord(firstGen?.generationInfo) ??
      asRecord(output.llmOutput);
    const usageMeta =
      asRecord(message?.usage_metadata) ??
      asRecord(output.llmOutput?.tokenUsage) ??
      asRecord(output.llmOutput?.usage) ??
      asRecord(responseMetadata?.tokenUsage) ??
      asRecord(responseMetadata?.usage);

    const model =
      asString(responseMetadata?.model_name) ??
      asString(responseMetadata?.model) ??
      asString(output.llmOutput?.modelName) ??
      asString(output.llmOutput?.model_name) ??
      ctx?.model;

    if (!model) {
      return;
    }

    const inputDetails = asRecord(usageMeta?.input_token_details) ?? asRecord(usageMeta?.prompt_tokens_details);

    const inputTokens =
      asNumber(usageMeta?.input_tokens) ??
      asNumber(usageMeta?.promptTokens) ??
      asNumber(usageMeta?.prompt_tokens) ??
      0;
    const outputTokens =
      asNumber(usageMeta?.output_tokens) ??
      asNumber(usageMeta?.completionTokens) ??
      asNumber(usageMeta?.completion_tokens) ??
      0;
    const cacheReadTokens =
      asNumber(inputDetails?.cache_read) ??
      asNumber(inputDetails?.cached_tokens) ??
      asNumber(usageMeta?.cache_read_input_tokens) ??
      0;
    const cacheWriteTokens =
      asNumber(inputDetails?.cache_creation) ??
      asNumber(usageMeta?.cache_creation_input_tokens) ??
      0;

    this.onRecord({
      node: ctx?.node,
      model,
      inputTokens,
      outputTokens,
      cacheReadTokens,
      cacheWriteTokens,
    });
  }

  handleLLMError(_err: unknown, runId: string): void {
    this.runs.delete(runId);
  }
}

function asRecord(value: unknown): Record<string, unknown> | undefined {
  return value && typeof value === "object" && !Array.isArray(value)
    ? (value as Record<string, unknown>)
    : undefined;
}

function asString(value: unknown): string | undefined {
  return typeof value === "string" && value.length > 0 ? value : undefined;
}

function asNumber(value: unknown): number | undefined {
  return typeof value === "number" && Number.isFinite(value) && value >= 0 ? value : undefined;
}
