const files = new Map<string, string>();
const dirs = new Map<string, string[]>();

export function registerVirtualFile(p: string, content: string): void {
  const norm = normalizeKey(p);
  files.set(norm, content);
  const idx = norm.lastIndexOf('/');
  const dir = idx > 0 ? norm.slice(0, idx) : '/';
  const name = idx >= 0 ? norm.slice(idx + 1) : norm;
  const list = dirs.get(dir) ?? [];
  if (!list.includes(name)) {
    list.push(name);
    dirs.set(dir, list);
  }
}

function normalizeKey(p: string): string {
  return String(p).replace(/\\/g, '/').replace(/\/+/g, '/').replace(/\/$/, '') || '/';
}

export function existsSync(p: string): boolean {
  const norm = normalizeKey(p);
  return files.has(norm) || dirs.has(norm);
}

export function readFileSync(p: string, _enc?: unknown): string {
  const norm = normalizeKey(p);
  const val = files.get(norm);
  if (val === undefined) {
    throw new Error(`ENOENT: virtual file not found: ${norm}`);
  }
  return val;
}

export function readdirSync(p: string, opts?: { withFileTypes?: boolean }): unknown[] {
  const norm = normalizeKey(p);
  const entries = dirs.get(norm) ?? [];
  if (opts?.withFileTypes) {
    return entries.map((name) => ({
      name,
      isFile: () => files.has(normalizeKey(`${norm}/${name}`)),
      isDirectory: () => dirs.has(normalizeKey(`${norm}/${name}`)),
    }));
  }
  return [...entries];
}

export default {
  existsSync,
  readFileSync,
  readdirSync,
  registerVirtualFile,
};
