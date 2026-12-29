export function join(...parts: string[]): string {
  return parts
    .filter((p) => p != null && p !== '')
    .join('/')
    .replace(/\\/g, '/')
    .replace(/\/+/g, '/');
}

export function resolve(...parts: string[]): string {
  const joined = join(...parts);
  return joined.startsWith('/') ? joined : `/${joined}`;
}

export function dirname(p: string): string {
  const norm = String(p).replace(/\\/g, '/').replace(/\/+$/, '');
  const idx = norm.lastIndexOf('/');
  return idx <= 0 ? '/' : norm.slice(0, idx);
}

export function basename(p: string, ext?: string): string {
  const norm = String(p).replace(/\\/g, '/').replace(/\/+$/, '');
  const idx = norm.lastIndexOf('/');
  const base = idx >= 0 ? norm.slice(idx + 1) : norm;
  if (ext && base.endsWith(ext)) return base.slice(0, -ext.length);
  return base;
}

export default { join, resolve, dirname, basename };
