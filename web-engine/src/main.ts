import './buffer-polyfill';
import { decodeBase64 } from './buffer-polyfill';
import { registerVirtualFile } from './vfs-shim';
import { loadChessData } from '@upstream-engine/chess';
import { LiveEngine } from '@upstream-engine/engine';
import { solveRoutesForEnemy } from '@upstream-shared/routes-solver';
import { MobileEngineBridge, type SimRunner } from './engine-bridge';

declare global {
  interface Window {
    AndroidBridge?: {
      onEngineUpdate(json: string): void;
      onEngineReady(): void;
      onEngineError(msg: string): void;
    };
    mobileEngine?: {
      pushFrame(t: number, dir: 'c2s' | 's2c', msg: number, dataB64: string, port: number): void;
      forceSim(): void;
      setSimSeeds(seeds: number): void;
      reset(): void;
    };
  }
}

const DATA_FILES = [
  'attribution-rules.json',
  'bosses.zh_CN.json',
  'char-names.zh_CN.json',
  'chess-id-map.zh_CN.json',
  'covenants.zh_CN.json',
  'effect-info.zh_CN.json',
  'enemy-names.zh_CN.json',
  'enemy-pool.json',
  'item-effects.json',
  'mode-enemies.json',
  'routes.json',
  'skill-info.zh_CN.json',
  'versions.json',
];

function createRealStrongholdSimRunner(): SimRunner {
  const worker = new Worker(new URL('./real-sim-worker.ts', import.meta.url), { type: 'module' });
  const pending = new Map<number, (val: any) => void>();

  worker.onmessage = (ev: MessageEvent) => {
    const msg = ev.data;
    const resolve = pending.get(msg?.id);
    if (!resolve) return;
    pending.delete(msg.id);
    if (msg.result) {
      resolve(msg.result);
    } else {
      console.warn('[StrongholdSim] worker returned error:', msg?.error);
      resolve({});
    }
  };

  worker.onerror = (err) => {
    console.error('[StrongholdSim] worker error:', err.message);
    for (const resolve of pending.values()) resolve({});
    pending.clear();
  };

  return {
    run(req) {
      return new Promise((resolve) => {
        pending.set(req.id, resolve);
        worker.postMessage({
          cmd: 'run',
          id: req.id,
          round: req.round,
          isBoss: req.isBoss,
          seeds: req.seeds,
          snapshot: req.snapshot,
        });
      });
    },
    cancel(id) {
      const resolve = pending.get(id);
      if (resolve) {
        pending.delete(id);
        resolve({});
      }
      worker.postMessage({ cmd: 'cancel', id });
    },
  };
}

async function bootstrap(): Promise<void> {
  try {
    let routeData: unknown = null;
    await Promise.all(
      DATA_FILES.map(async (file) => {
        const resp = await fetch(`./data/${file}`);
        if (!resp.ok) return;
        const text = await resp.text();
        registerVirtualFile(`/data/${file}`, text);
        if (file === 'routes.json') {
          routeData = JSON.parse(text);
        }
      }),
    );

    const chessData = loadChessData('/');
    const liveEngine = new LiveEngine(chessData, 4, false);

    const bridge = new MobileEngineBridge({
      engine: liveEngine as any,
      routeData,
      solveRoute: (rd, st, target) => solveRoutesForEnemy(rd, st, target) as any,
      simRunner: createRealStrongholdSimRunner(),
      debounceMs: 400,
      simSeeds: 10,
      decodeBase64,
      onUpdate: (snapshot) => {
        window.AndroidBridge?.onEngineUpdate(JSON.stringify(snapshot));
      },
    });

    window.mobileEngine = {
      pushFrame: (t, dir, msg, dataB64, port) => bridge.pushFrame(t, dir, msg, dataB64, port),
      forceSim: () => bridge.forceSim(),
      setSimSeeds: (seeds) => bridge.setSimSeeds(seeds),
      reset: () => bridge.reset(),
    };

    window.AndroidBridge?.onEngineReady();
  } catch (err) {
    window.AndroidBridge?.onEngineError(String(err));
  }
}

void bootstrap();
