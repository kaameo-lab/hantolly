import { HantollyError, type QueuedUsageJob, type UsageQueue } from "./types.ts";

export interface MemoryQueueOptions {
  maxQueueSize?: number;
  maxRetries?: number;
  baseDelayMs?: number;
  onDrop?: (job: QueuedUsageJob, reason: Error) => void;
}

type Sender = (job: QueuedUsageJob) => Promise<void>;

/**
 * Zero-dependency in-memory retry queue that preserves the exact Idempotency-Key
 * across retries so network failures never double-count usage.
 */
export class MemoryQueue implements UsageQueue {
  private readonly maxQueueSize: number;
  private readonly maxRetries: number;
  private readonly baseDelayMs: number;
  private readonly onDrop?: (job: QueuedUsageJob, reason: Error) => void;
  private readonly pending: QueuedUsageJob[] = [];
  private sender?: Sender;
  private draining: Promise<void> | null = null;
  private closed = false;

  constructor(options: MemoryQueueOptions = {}) {
    this.maxQueueSize = options.maxQueueSize ?? 1_000;
    this.maxRetries = options.maxRetries ?? 3;
    this.baseDelayMs = options.baseDelayMs ?? 200;
    this.onDrop = options.onDrop;
  }

  bindSender(sender: Sender): void {
    this.sender = sender;
  }

  enqueue(job: QueuedUsageJob): void {
    if (this.closed) {
      throw new Error("Cannot enqueue usage job after queue is closed");
    }
    if (this.pending.length >= this.maxQueueSize) {
      const err = new Error(`MemoryQueue capacity (${this.maxQueueSize}) exceeded`);
      this.onDrop?.(job, err);
      return;
    }
    this.pending.push(job);
    void this.ensureDraining();
  }

  size(): number {
    return this.pending.length;
  }

  async flush(): Promise<void> {
    await this.ensureDraining();
  }

  async close(): Promise<void> {
    this.closed = true;
    await this.flush();
  }

  private ensureDraining(): Promise<void> {
    if (this.draining) {
      return this.draining;
    }
    this.draining = this.drainLoop().finally(() => {
      this.draining = null;
    });
    return this.draining;
  }

  private async drainLoop(): Promise<void> {
    while (this.pending.length > 0) {
      const job = this.pending.shift();
      if (!job) break;
      await this.deliverWithRetry(job);
    }
  }

  private async deliverWithRetry(job: QueuedUsageJob): Promise<void> {
    const send = this.sender;
    if (!send) {
      throw new Error("MemoryQueue sender is not bound");
    }
    let attempt = 0;
    while (true) {
      try {
        await send(job);
        return;
      } catch (err) {
        const error = err instanceof Error ? err : new Error(String(err));
        const retryable = isRetryableError(error);
        if (!retryable || attempt >= this.maxRetries) {
          this.onDrop?.(job, error);
          return;
        }
        const delayMs = this.baseDelayMs * 2 ** attempt;
        attempt++;
        await sleep(delayMs);
      }
    }
  }
}

function isRetryableError(err: Error): boolean {
  if (err instanceof HantollyError) {
    return err.status >= 500 || err.status === 429;
  }
  return true;
}

function sleep(ms: number): Promise<void> {
  return new Promise((resolve) => setTimeout(resolve, ms));
}
