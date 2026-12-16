/**
 * Database pack: one file holding many gzip-compressed entries, read by random access.
 *
 *   "RSDB0001" | u32le dirLen | dir (gzip JSON: { name: [offset, length] }) | blobs...
 *
 * Offsets are relative to the first byte after the directory.
 */

export const PACK_MAGIC = 'RSDB0001';

export interface RandomAccess {
  readonly size: number;
  read(offset: number, length: number): Promise<Uint8Array>;
}

async function gunzip(bytes: Uint8Array): Promise<Uint8Array> {
  const stream = new Blob([bytes as BlobPart]).stream().pipeThrough(new DecompressionStream('gzip'));
  return new Uint8Array(await new Response(stream).arrayBuffer());
}

export class Pack {
  private readonly src: RandomAccess;
  private readonly dir: Record<string, [number, number]>;
  private readonly base: number;

  private constructor(src: RandomAccess, dir: Record<string, [number, number]>, base: number) {
    this.src = src;
    this.dir = dir;
    this.base = base;
  }

  static async open(src: RandomAccess): Promise<Pack> {
    const head = await src.read(0, 12);
    if (head.length < 12 || new TextDecoder().decode(head.subarray(0, 8)) !== PACK_MAGIC) {
      throw new Error('це не файл бази RenScan');
    }
    const dirLen = new DataView(head.buffer, head.byteOffset, 12).getUint32(8, true);
    const dirBytes = await gunzip(await src.read(12, dirLen));
    return new Pack(src, JSON.parse(new TextDecoder().decode(dirBytes)), 12 + dirLen);
  }

  has(name: string): boolean {
    return name in this.dir;
  }

  names(prefix = ''): string[] {
    return Object.keys(this.dir).filter((n) => n.startsWith(prefix));
  }

  async bytes(name: string): Promise<Uint8Array> {
    const e = this.dir[name];
    if (!e) throw new Error(`у базі немає "${name}"`);
    return gunzip(await this.src.read(this.base + e[0], e[1]));
  }

  async text(name: string): Promise<string> {
    return new TextDecoder().decode(await this.bytes(name));
  }

  async json<T>(name: string): Promise<T> {
    return JSON.parse(await this.text(name)) as T;
  }
}

/** A File/Blob (from a file picker) as a random-access source. */
export function blobSource(blob: Blob): RandomAccess {
  return {
    size: blob.size,
    async read(offset, length) {
      return new Uint8Array(await blob.slice(offset, offset + length).arrayBuffer());
    },
  };
}
