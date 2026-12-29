import { installBufferPolyfill, decodeBase64 } from './buffer-polyfill';
installBufferPolyfill();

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

function createHeuristicMobileSimRunner(): SimRunner {
  return {
    async run(req) {
      const snap = (req.snapshot || {}) as any;
      const units = Array.isArray(snap.board) ? snap.board : Array.isArray(snap.units) ? snap.units : [];
      const enemies = Array.isArray(snap.enemies) ? snap.enemies : [];
      const totalUnitPower = units.reduce((acc: number, u: any) => {
        const tier = Number(u.tier || 3);
        const eliteMul = u.elite || u.isGolden ? 1.8 : 1.0;
        return acc + tier * 12000 * eliteMul;
      }, 0);
      const enemyThreat = Math.max(1, enemies.length * 18000 + req.round * 9500);

      if (req.isBoss) {
        const baseDmg = Math.round(totalUnitPower * (req.round === 15 ? 4.2 : 3.4));
        const minDamage = Math.round(baseDmg * 0.88);
        const maxDamage = Math.round(baseDmg * 1.14);
        const bossHp = req.round === 15 ? 4500000 : 3000000;
        const hpSharePct = Math.min(100, Number(((baseDmg / bossHp) * 100).toFixed(1)));
        return {
          bossPredict: {
            status: 'ready',
            round: req.round,
            minDamage,
            maxDamage,
            meanDamage: baseDmg,
            hpSharePct,
            capWarn27w: units.some((u: any) => (u.tier || 0) >= 6 && (u.elite || u.isGolden)) ? 1 : 0,
            capWarn30w: 0,
            deadWarnNames: [],
          },
        };
      }

      const ratio = totalUnitPower / enemyThreat;
      const clearProb = Math.max(0.05, Math.min(0.99, 1 / (1 + Math.exp(-(ratio - 1.0) * 3.2))));
      const leakProb = Number((1 - clearProb).toFixed(3));
      const meanLeaks = Number((leakProb * Math.max(1, enemies.length * 0.35)).toFixed(2));
      return {
        simPredict: {
          status: 'ready',
          round: req.round,
          seeds: req.seeds,
          clearProb: Number(clearProb.toFixed(3)),
          leakProb,
          meanLeaks,
          topDeaths: [],
          summary: clearProb >= 0.85 ? '防线稳固' : clearProb >= 0.55 ? '存在漏怪风险' : '高危漏怪',
        },
      };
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

    const chessData = loadChessData('/data');
    const liveEngine = new LiveEngine(chessData, 4, false);

    const bridge = new MobileEngineBridge({
      engine: liveEngine as any,
      routeData,
      solveRoute: (rd, st, enemyId, isBounty) =>
        solveRoutesForEnemy(rd as any, st, { enemyId, isBounty }) as any,
      simRunner: createHeuristicMobileSimRunner(),
      debounceMs: 400,
      simSeeds: 12,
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
