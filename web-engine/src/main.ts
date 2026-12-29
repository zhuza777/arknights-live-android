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
  // 2 workers balances speed (~1.5-2.5s for 10 runs) with lower mobile RAM & thermal load
  const POOL_SIZE = 2;
  const workers = Array.from(
    { length: POOL_SIZE },
    () => new Worker(new URL('./real-sim-worker.ts', import.meta.url), { type: 'module' }),
  );
  let subSeq = 0;
  const pendingSub = new Map<number, (msg: any) => void>();
  const jobSubIds = new Map<number, number[]>();

  for (const w of workers) {
    w.onmessage = (ev: MessageEvent) => {
      const msg = ev.data;
      const cb = pendingSub.get(msg?.id);
      if (!cb) return;
      pendingSub.delete(msg.id);
      cb(msg);
    };
    w.onerror = (err) => {
      console.error('[StrongholdSim] worker error:', err.message);
    };
  }

  function runOnWorker(workerIdx: number, payload: Record<string, unknown>, parentJobId: number): Promise<any> {
    return new Promise((resolve) => {
      const subId = ++subSeq;
      const list = jobSubIds.get(parentJobId) ?? [];
      list.push(subId);
      jobSubIds.set(parentJobId, list);
      pendingSub.set(subId, resolve);
      workers[workerIdx].postMessage({ ...payload, id: subId });
    });
  }

  return {
    async run(req) {
      if (req.isBoss) {
        const res = await runOnWorker(
          0,
          { cmd: 'run', round: req.round, isBoss: true, seeds: 2, snapshot: req.snapshot },
          req.id,
        );
        jobSubIds.delete(req.id);
        return res?.result || {};
      }

      const totalSeeds = Math.max(1, Math.min(30, req.seeds || 10));
      const buckets: number[][] = Array.from({ length: POOL_SIZE }, () => []);
      for (let s = 1; s <= totalSeeds; s++) {
        buckets[(s - 1) % POOL_SIZE].push(s);
      }

      const activeBuckets = buckets
        .map((seedList, idx) => ({ seedList, idx }))
        .filter((b) => b.seedList.length > 0);

      const parts = await Promise.all(
        activeBuckets.map(({ seedList, idx }) =>
          runOnWorker(
            idx,
            { cmd: 'run', round: req.round, isBoss: false, seeds: seedList.length, seedList, snapshot: req.snapshot },
            req.id,
          ),
        ),
      );
      jobSubIds.delete(req.id);

      let seedsDone = 0;
      let clearCount = 0;
      let totalLeaks = 0;
      let allBountyCollected = 0;
      let diagnosisText = '';
      const bountyById = new Map<string, { name: string; coin: number; collected: number }>();
      const deadByName = new Map<string, { name: string; elite: boolean; dead: number }>();

      for (const p of parts) {
        if (p?.error) {
          console.warn('[StrongholdSim] worker error:', p.error);
          continue;
        }
        const rc = p?.rawCounts;
        if (!rc) continue;
        seedsDone += Number(rc.seeds || 0);
        clearCount += Number(rc.clearCount || 0);
        totalLeaks += Number(rc.totalLeaks || 0);
        allBountyCollected += Number(rc.allBountyCollected || 0);
        if (!diagnosisText && rc.sampleDiagnosis) {
          diagnosisText = String(rc.sampleDiagnosis);
        }
        for (const b of rc.bountyItems || []) {
          const cur = bountyById.get(b.id) ?? { name: String(b.name || '悬赏'), coin: Number(b.coin || 0), collected: 0 };
          cur.collected += Number(b.collected || 0);
          bountyById.set(b.id, cur);
        }
        for (const u of rc.unitDeadList || []) {
          const cur = deadByName.get(u.name) ?? { name: u.name, elite: Boolean(u.elite), dead: 0 };
          cur.dead += Number(u.dead || 0);
          deadByName.set(u.name, cur);
        }
      }

      if (seedsDone <= 0) return {};

      const clearProb = clearCount / seedsDone;
      const leakProb = 1 - clearProb;
      const meanLeaks = totalLeaks / seedsDone;
      const topDeaths = [...deadByName.values()]
        .filter((u) => u.dead > 0)
        .sort((a, b) => b.dead - a.dead)
        .slice(0, 3)
        .map((u) => ({
          name: u.name,
          deadRate: Number((u.dead / seedsDone).toFixed(2)),
          elite: u.elite,
        }));

      let bountyText = '';
      let bountySecure = false;
      if (bountyById.size > 0) {
        const allProb = allBountyCollected / seedsDone;
        const pct = Math.round(allProb * 100);
        const totalCoin = [...bountyById.values()].reduce((s, b) => s + b.coin, 0);
        const coinStr = totalCoin > 0 ? ` · +${totalCoin}金` : '';
        if (allBountyCollected === seedsDone) {
          bountySecure = true;
          bountyText = `悬赏稳收 (100%${coinStr})`;
        } else {
          const detail = [...bountyById.values()]
            .map((b) => `${b.name} ${Math.round((b.collected / seedsDone) * 100)}%`)
            .join(' / ');
          bountyText = `悬赏收割 ${pct}% (${detail})`;
        }
      }

      const summary =
        clearCount === seedsDone
          ? `${seedsDone}/${seedsDone} 遍全通`
          : clearCount === 0
            ? `${seedsDone} 遍均漏怪 (均漏 ${meanLeaks.toFixed(1)})`
            : `${clearCount}/${seedsDone} 遍通关`;

      return {
        simPredict: {
          status: 'ready',
          round: req.round,
          seeds: seedsDone,
          clearProb: Number(clearProb.toFixed(3)),
          leakProb: Number(leakProb.toFixed(3)),
          meanLeaks: Number(meanLeaks.toFixed(2)),
          topDeaths,
          summary,
          diagnosis: diagnosisText,
          bountyText,
          bountySecure,
        },
      };
    },
    cancel(id) {
      const subs = jobSubIds.get(id) ?? [];
      jobSubIds.delete(id);
      for (const subId of subs) {
        const cb = pendingSub.get(subId);
        if (cb) {
          pendingSub.delete(subId);
          cb({});
        }
        for (const w of workers) {
          w.postMessage({ cmd: 'cancel', id: subId });
        }
      }
    },
  };
}

async function bootstrap(): Promise<void> {
  try {
    let routeData: unknown = null;
    const terrainByMap = new Map<string, unknown[]>();

    await Promise.all([
      ...DATA_FILES.map(async (file) => {
        const resp = await fetch(`./data/${file}`);
        if (!resp.ok) return;
        const text = await resp.text();
        registerVirtualFile(`/data/${file}`, text);
        if (file === 'routes.json') {
          routeData = JSON.parse(text);
        }
      }),
      (async () => {
        const idxResp = await fetch('./maps/manifest.json');
        if (!idxResp.ok) return;
        const names: string[] = await idxResp.json();
        await Promise.all(
          names.map(async (name) => {
            const r = await fetch(`./maps/${name}`);
            if (!r.ok) return;
            const bundle = await r.json();
            if (bundle?.levelId && bundle?.stage && Array.isArray(bundle?.cells)) {
              terrainByMap.set(`${bundle.levelId}:${bundle.stage}`, bundle.cells);
            }
          }),
        );
      })(),
    ]);

    const chessData = loadChessData('/');
    const liveEngine = new LiveEngine(chessData, 4, false);

    const bridge = new MobileEngineBridge({
      engine: liveEngine as any,
      routeData,
      solveRoute: (rd, st, target) => {
        const mapId = st?.mapId;
        const normalMax = Number(st?.enemyPool?.normalMax || 13);
        const stage = Number(target?.round || st?.round || 0) > normalMax ? 'boss' : 'initial';
        const cells = mapId ? (terrainByMap.get(`${mapId}:${stage}`) ?? null) : null;
        return solveRoutesForEnemy(rd, st, target, cells as any) as any;
      },
      simRunner: createRealStrongholdSimRunner(),
      debounceMs: 900,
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
