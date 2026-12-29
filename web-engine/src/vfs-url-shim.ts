export function fileURLToPath(u: string | URL): string {
  const s = typeof u === 'string' ? u : u.href;
  return s.replace(/^file:\/\//, '');
}

export function pathToFileURL(p: string): URL {
  const norm = p.startsWith('/') ? p : `/${p}`;
  return new URL(`file://${norm}`);
}

export default { fileURLToPath, pathToFileURL };
