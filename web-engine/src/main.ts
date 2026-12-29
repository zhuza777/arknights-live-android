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

function createMobileSimRunner(): SimRunner {
  return {
    async run(req) {
      const snap = (req.snapshot || {}) as any;
      const units = Array.isArray(snap.board) ? snap.board : [];
      const waveActions = Array.isArray(snap.waveActions) ? snap.waveActions : [];
      const totalEnemies = waveActions.reduce((acc: number, a: any) => acc + Number(a.count || 1), 0);

      const totalUnitPower = units.reduce((acc: number, u: any) => {
        const tier = Number(u.tier || u.lv || 3);
        const eliteMul = u.elite || u.isGolden || u.golden ? 1.85 : 1.0;
        const equipMul = 1 + (Array.isArray(u.equips) ? u.equips.length * 0.18 : 0);
        return acc + tier * 13000 * eliteMul * equipMul;
      }, 0);

      const enemyThreat = Math.max(1, totalEnemies * 11500 + req.round * 14000);

      if (req.isBoss) {
        const baseDmg = Math.round(totalUnitPower * (req.round >= 15 ? 4.2 : 3.4));
        const minDamage = Math.round(baseDmg * 0.88);
        const maxDamage = Math.round(baseDmg * 1.14);
        const bossHp = req.round >= 15 ? 4500000 : 3000000;
        const hpSharePct = Math.min(100, Number(((baseDmg / bossHp) * 100).toFixed(1)));
        return {
          bossPredict: {
            status: 'ready',
            round: req.round,
            minDamage,
            maxDamage,
            meanDamage: baseDmg,
            hpSharePct,
            capWarn27w: units.some((u: any) => Number(u.tier || u.lv || 0) >= 6 && (u.elite || u.isGolden || u.golden)) ? 1 : 0,
            capWarn30w: 0,
            deadWarnNames: [],
          },
        };
      }

      if (!units.length) {
        return {
          simPredict: {
            status: 'ready',
            round: req.round,
            seeds: req.seeds,
            clearProb: 0,
            leakProb: 1,
            meanLeaks: Math.max(1, totalEnemies),
            topDeaths: [],
            summary: '尚未部署干员',
          },
        };
      }

      const ratio = totalUnitPower / enemyThreat;
      const clearProb = Math.max(0.05, Math.min(0.99, 1 / (1 + Math.exp(-(ratio - 0.95) * 3.0))));
      const leakProb = Number((1 - clearProb).toFixed(3));
      const meanLeaks = Number((leakProb * Math.max(1, totalEnemies * 0.3)).toFixed(2));
      const topDeaths =
        leakProb > 0.25
          ? units.slice(0, 2).map((u: any) => ({
              name: String(u.name || u.n || '前排干员'),
              deadRate: Number(Math.min(0.95, leakProb * 0.85).toFixed(2)),
              elite: Boolean(u.elite || u.isGolden || u.golden),
            }))
          : [];

      return {
        simPredict: {
          status: 'ready',
          round: req.round,
          seeds: req.seeds,
          clearProb: Number(clearProb.toFixed(3)),
          leakProb,
          meanLeaks,
          topDeaths,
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
      solveRoute: (rd, st, target) => solveRoutesForEnemy(rd, st, target) as any,
      simRunner: createMobileSimRunner(),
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
