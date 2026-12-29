import fs from 'node:fs';
import path from 'node:path';
import { fileURLToPath } from 'node:url';
import { defineConfig } from 'vite';

const __dirname = path.dirname(fileURLToPath(import.meta.url));

function resolveUpstreamRoot(): string {
  const candidates = [
    process.env.UPSTREAM_ROOT,
    path.resolve(__dirname, '../upstream/arknights-live'),
    '/home/zhuza/.gemini/antigravity/brain/72539c70-1e85-4350-85d1-ab1be8cec9bd/scratch/arknights-live',
  ].filter(Boolean) as string[];

  for (const dir of candidates) {
    if (fs.existsSync(path.join(dir, 'src/engine/engine.ts'))) {
      return dir;
    }
  }
  return candidates[0];
}

const upstreamRoot = resolveUpstreamRoot();

export default defineConfig({
  root: __dirname,
  base: './',
  resolve: {
    alias: {
      '@upstream-engine': path.join(upstreamRoot, 'src/engine'),
      '@upstream-shared': path.join(upstreamRoot, 'ui/shared'),
      '@upstream-scripts': path.join(upstreamRoot, 'scripts'),
      '@stronghold-sim': path.join(upstreamRoot, 'vendor/stronghold-sim'),
      'node:fs': path.join(__dirname, 'src/vfs-shim.ts'),
      'node:path': path.join(__dirname, 'src/vfs-path-shim.ts'),
      'node:url': path.join(__dirname, 'src/vfs-url-shim.ts'),
      'node:timers/promises': path.join(__dirname, 'src/vfs-timers-shim.ts'),
      'fs': path.join(__dirname, 'src/vfs-shim.ts'),
      'path': path.join(__dirname, 'src/vfs-path-shim.ts'),
      'url': path.join(__dirname, 'src/vfs-url-shim.ts'),
      'buffer': 'buffer/'
    }
  },
  define: {
    'process.env': '{}'
  },
  worker: {
    format: 'es'
  },
  build: {
    outDir: path.resolve(__dirname, '../app/src/main/assets/engine'),
    emptyOutDir: false,
    target: 'es2022',
    minify: 'esbuild',
    rollupOptions: {
      input: path.resolve(__dirname, 'index.html')
    }
  }
});
