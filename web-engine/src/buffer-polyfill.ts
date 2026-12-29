import { Buffer } from 'buffer';

const g = globalThis as Record<string, unknown>;
if (!g.Buffer) {
  g.Buffer = Buffer;
}

export function installBufferPolyfill(): void {
  if (!g.Buffer) {
    g.Buffer = Buffer;
  }
}

export function decodeBase64(b64: string): Buffer {
  return Buffer.from(b64, 'base64');
}
