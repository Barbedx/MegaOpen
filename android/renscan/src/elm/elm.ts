import type { Transport } from '../transport/types';

export interface ElmLog {
  tx(cmd: string): void;
  rx(text: string, ms: number): void;
  err(text: string): void;
}

export class ElmTimeout extends Error {
  constructor(
    readonly cmd: string,
    readonly partial: string,
  ) {
    super(`таймаут на "${cmd}"`);
  }
}

export class ElmClosed extends Error {
  constructor() {
    super("з'єднання закрито");
  }
}

/**
 * Command/response layer over a byte transport. An ELM327 answers every command with
 * text terminated by the '>' prompt; commands are strictly one at a time, so calls are queued.
 */
export class Elm {
  private rx = '';
  private readonly dec = new TextDecoder();
  private readonly enc = new TextEncoder();
  private waiter: ((v: string | null) => void) | null = null;
  private chain: Promise<unknown> = Promise.resolve();
  private open = true;

  constructor(
    private readonly transport: Transport,
    private readonly log?: ElmLog,
  ) {}

  /** Feed bytes received from the transport. */
  feed(bytes: Uint8Array): void {
    this.rx += this.dec.decode(bytes, { stream: true });
    const i = this.rx.indexOf('>');
    if (i >= 0 && this.waiter) {
      const resp = this.rx.slice(0, i);
      this.rx = this.rx.slice(i + 1);
      const w = this.waiter;
      this.waiter = null;
      w(resp);
    }
  }

  /** Tell the layer the link is gone; a pending command rejects with ElmClosed. */
  closed(): void {
    this.open = false;
    if (this.waiter) {
      const w = this.waiter;
      this.waiter = null;
      w(null);
    }
  }

  /** Send one command and resolve with the cleaned response lines joined by '\n'. */
  send(cmd: string, timeoutMs = 6000): Promise<string> {
    const run = () => this.exchange(cmd, timeoutMs);
    const p = this.chain.then(run, run);
    this.chain = p.catch(() => {});
    return p;
  }

  private async exchange(cmd: string, timeoutMs: number): Promise<string> {
    if (!this.open) throw new ElmClosed();
    this.rx = '';
    this.log?.tx(cmd);
    const t0 = performance.now();
    let timer: ReturnType<typeof setTimeout> | undefined;
    const answer = new Promise<string | null | undefined>((resolve) => {
      this.waiter = resolve;
      timer = setTimeout(() => {
        this.waiter = null;
        resolve(undefined);
      }, timeoutMs);
    });
    try {
      await this.transport.write(this.enc.encode(cmd + '\r'));
    } catch (e) {
      clearTimeout(timer);
      this.waiter = null;
      throw e;
    }
    const resp = await answer;
    clearTimeout(timer);
    if (resp === null) throw new ElmClosed();
    if (resp === undefined) {
      const err = new ElmTimeout(cmd, this.rx);
      this.log?.err(`${err.message}, у буфері: ${JSON.stringify(this.rx)}`);
      throw err;
    }
    const clean = cleanResponse(resp, cmd);
    this.log?.rx(clean || '(порожньо)', Math.round(performance.now() - t0));
    return clean;
  }
}

/** Normalise line endings, drop empty lines and the command echo (present until ATE0). */
export function cleanResponse(raw: string, cmd: string): string {
  const lines = raw
    .replace(/\0/g, '')
    .split(/[\r\n]+/)
    .map((l) => l.trim())
    .filter((l) => l.length > 0);
  if (lines.length > 0 && lines[0].replace(/\s/g, '').toUpperCase() === cmd.replace(/\s/g, '').toUpperCase()) {
    lines.shift();
  }
  return lines.join('\n');
}
