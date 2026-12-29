import './buffer-polyfill';

import * as dataMod from '@stronghold-sim/server/data.js';
import * as gdMod from '@stronghold-sim/server/match/gamedata.js';
import * as simdataMod from '@stronghold-sim/server/sim/simdata.js';
import * as specMod from '@stronghold-sim/server/sim/spec.js';
import * as fieldsMod from '@stronghold-sim/server/match/fields.js';
import * as wavesMod from '@stronghold-sim/server/match/waves.js';
import * as assaultMod from '@stronghold-sim/server/match/finalAssault.js';
import * as rngMod from '@stronghold-sim/server/sim/rng.js';
import * as choicesMod from '@stronghold-sim/server/sim/content/choices.js';
import * as diyMod from '@stronghold-sim/server/match/player/diy.js';
import * as rulesMod from '@stronghold-sim/shared/plugins/rules.js';
import * as potentialMod from '@stronghold-sim/shared/potential.js';
import * as constantsMod from '@stronghold-sim/shared/constants.js';
import * as simConstantsMod from '@stronghold-sim/server/sim/constants.js';
import * as dirMod from '@stronghold-sim/server/sim/dir.js';
import * as targetingMod from '@stronghold-sim/server/sim/targeting.js';
import * as supportMod from '@stronghold-sim/server/sim/content/support/index.js';
import * as unitMod from '@stronghold-sim/server/sim/units.js';
import * as calculationMod from '@stronghold-sim/server/sim/attack/calculation.js';
import { createSpecBuilder } from '@upstream-scripts/sim-spec-builder.mjs';
import { runBossPrediction } from '@upstream-scripts/sim-boss.mjs';

const SIM_DATA_FILES = [
  'backups', 'bands', 'bonds', 'bosses', 'chess', 'choices', 'config',
  'effects', 'enemies', 'factions', 'garrisons', 'items', 'stages',
  'tokens', 'tuning', 'waves',
];

const QUIET_LOGGER = { info() {}, warn() {}, error() {}, debug() {} };

const mods: any = {
  BOSS_HIT_LIMIT: constantsMod.BOSS_HIT_LIMIT,
  BOSS_PROBE_VERSION: constantsMod.BOSS_PROBE_VERSION,
  Unit: unitMod.Unit,
  calculateBaseDamage: calculationMod.calculateBaseDamage,
  estimateTargetDamage: calculationMod.estimateTargetDamage,
  mitigate: calculationMod.mitigate,
  getVersionData: dataMod.getVersionData,
  setData: dataMod.setData,
  GameData: gdMod.GameData,
  DataSource: simdataMod.DataSource,
  buildBattleSpec: specMod.buildBattleSpec,
  createBattleFromSpec: specMod.createBattleFromSpec,
  buildBossWave: wavesMod.buildBossWave,
  bossFieldSpawns: wavesMod.bossFieldSpawns,
  SharedBossPool: assaultMod.SharedBossPool,
  bossLayerGainsEnabled: assaultMod.bossLayerGainsEnabled,
  bossPoolHp: assaultMod.bossPoolHp,
  createRng: rngMod.createRng,
  roundMods: wavesMod.roundMods,
  withBounties: wavesMod.withBounties,
  classOf: wavesMod.classOf,
  bountyOf: choicesMod.bountyOf,
  mapAliases: choicesMod.mapAliases,
  hasBattlePart: choicesMod.hasBattlePart,
  gateOf: choicesMod.gateOf,
  benchGate: choicesMod.benchGate,
  diyGameData: diyMod.diyGameData,
  grantedBondsByMorph: rulesMod.grantedBondsByMorph,
  CULTIVATE_EFFECTS: potentialMod.CULTIVATE_EFFECTS,
  GEO: constantsMod.GEO,
  BOND_LAYER_CAP: constantsMod.BOND_LAYER_CAP,
  COLS: simConstantsMod.COLS,
  frontOf: dirMod.frontOf,
  absoluteRangeKeys: targetingMod.absoluteRangeKeys,
  unitBonds: supportMod.unitBonds,
  isMember: supportMod.isMember,
  tierOf: supportMod.tierOf,
  rowMates: supportMod.rowMates,
  setGameData: supportMod.setGameData,
};

let ctx: {
  spVersion: string;
  raw: Record<string, any>;
  ds: any;
  gds: Map<string, any>;
  builder: any;
} | null = null;

let initPromise: Promise<void> | null = null;
const cancelledIds = new Set<number>();

async function ensureInit(): Promise<void> {
  if (ctx) return;
  if (!initPromise) {
    initPromise = (async () => {
      const raw: Record<string, any> = {};
      await Promise.all(
        SIM_DATA_FILES.map(async (key) => {
          const resp = await fetch(`../sim-data/${key}.json`);
          if (!resp.ok) return;
          raw[key] = await resp.json();
        }),
      );
      dataMod.setData(raw);
      const ds = new simdataMod.DataSource(raw, null);
      const builder = createSpecBuilder(mods);
      ctx = {
        spVersion: 'act3autochess@V3_1_1',
        raw,
        ds,
        gds: new Map(),
        builder,
      };
    })();
  }
  await initPromise;
}

function runSingleBattle(
  spec: any,
  seed: number,
  ds: any,
  players: string[],
  isCancelled: () => boolean,
) {
  const seededSpec = { ...spec, seed };
  const battle = specMod.createBattleFromSpec(seededSpec, ds, {
    recordEvents: false,
    logger: QUIET_LOGGER,
  });
  const leakEvents: Array<{ name: string; sr: number; fly: boolean }> = [];
  const deathEvents: Array<{ name: string; time: number; r: number }> = [];
  battle.on?.('enemyLeak', ({ enemy: e }: any) => {
    if (!e || e.counted === false) return;
    leakEvents.push({
      name: String(e.name || e.defId || '敌人'),
      sr: Math.round(Number(e.spawnY ?? 10)),
      fly: Boolean(e.motion === 'FLY' || e.isFlying),
    });
  });
  battle.on?.('unitDeath', ({ unit: u }: any) => {
    if (u?.kind === 'op') {
      deathEvents.push({
        name: String(u.name || u.defId || '干员'),
        time: Number(battle.time || 0),
        r: Number(u.homeR ?? u.tileR ?? 10),
      });
    }
  });
  const job = new fieldsMod.HeadlessJob(battle, { players });
  while (!job.run(4)) {
    if (isCancelled()) return null;
  }
  const out = job.output();
  return { out, leakEvents, deathEvents, reason: battle.reason };
}

function buildShortDiagnosis(
  leakEvents: Array<{ name: string; sr: number; fly: boolean }>,
  deathEvents: Array<{ name: string; time: number; r: number }>,
  reason: string,
): string {
  if (!leakEvents.length && reason === 'timeout') {
    return '战斗超时未清完';
  }
  if (!leakEvents.length) return '';

  const counts = new Map<string, { name: string; count: number; fly: boolean; srSum: number }>();
  for (const l of leakEvents) {
    const cur = counts.get(l.name) ?? { name: l.name, count: 0, fly: l.fly, srSum: 0 };
    cur.count += 1;
    cur.srSum += l.sr;
    counts.set(l.name, cur);
  }
  const top = [...counts.values()].sort((a, b) => b.count - a.count)[0];
  if (!top) return '';

  const avgSr = top.srSum / top.count;
  // Stronghold board rows: r0 = 9..12 (12=top lane, 9=bottom lane)
  const lane = top.fly ? '防空不足' : avgSr >= 11 ? '上路被突破' : avgSr <= 9.6 ? '下路被突破' : '中路被突破';
  const deadNames = [...new Set(deathEvents.map((d) => d.name))].slice(0, 2);
  const deadPart = deadNames.length ? ` · ${deadNames.join('/')}阵亡` : '';
  return `${lane}${deadPart}（主漏：${top.name}）`;
}

function missedKill(b: any, pp: any, unspawned: any, spawns: any[]): boolean {
  if (pp?.leaked?.some((l: any) => l?.mods?.bountyId === b.id)) return true;
  return Boolean(
    unspawned?.some((u: any) => {
      if (u?.mods?.bountyId) return u.mods.bountyId === b.id;
      if (u?.tag !== 'bounty' || u?.enemyKey !== b.enemyId) return false;
      return spawns.some((s: any) => {
        if (s?.mods?.bountyId !== b.id) return false;
        for (let i = 0; i < (s.count || 1); i++) {
          if (Math.abs(u.time - (s.time + i * (s.interval || 0))) < 1e-6) return true;
        }
        return false;
      });
    }),
  );
}

async function handleRun(msg: {
  id: number;
  round: number;
  isBoss: boolean;
  seeds: number;
  seedList?: number[];
  snapshot: any;
}) {
  await ensureInit();
  if (!ctx || cancelledIds.has(msg.id)) return;

  const seedList = Array.isArray(msg.seedList) && msg.seedList.length
    ? msg.seedList
    : Array.from({ length: Math.max(1, Math.min(30, Number(msg.seeds) || 10)) }, (_, i) => i + 1);
  const seeds = seedList.length;

  if (msg.isBoss) {
    const bossRes: any = await runBossPrediction(msg.snapshot, ctx, mods, ctx.builder, {
      cancelled: () => cancelledIds.has(msg.id),
      onResult: (partial: any, isPartial: boolean) => {
        if (cancelledIds.has(msg.id)) return;
        const mean = Math.round(Number(partial?.meanDamage ?? partial?.damage ?? 0));
        const min = Math.round(Number(partial?.minDamage ?? mean));
        const max = Math.round(Number(partial?.maxDamage ?? mean));
        const hpShare = Number(partial?.hpSharePct ?? partial?.sharePct ?? 0);
        (self as any).postMessage({
          id: msg.id,
          partial: isPartial,
          result: {
            bossPredict: {
              status: 'ready',
              round: msg.round,
              minDamage: min,
              maxDamage: max,
              meanDamage: mean,
              hpSharePct: Number(hpShare.toFixed(1)),
              rank: partial?.rank ?? null,
              capWarn27w: Number(partial?.capWarn27w ?? 0),
              capWarn30w: Number(partial?.capWarn30w ?? 0),
              deadWarnNames: Array.isArray(partial?.deadWarnNames) ? partial.deadWarnNames : [],
              progressText: isPartial ? '首遍完成，追加第二遍…' : '',
            },
          },
        });
      },
    });
    if (bossRes && !cancelledIds.has(msg.id)) {
      const mean = Math.round(Number(bossRes.meanDamage ?? bossRes.damage ?? 0));
      const min = Math.round(Number(bossRes.minDamage ?? mean));
      const max = Math.round(Number(bossRes.maxDamage ?? mean));
      const hpShare = Number(bossRes.hpSharePct ?? bossRes.sharePct ?? 0);
      (self as any).postMessage({
        id: msg.id,
        result: {
          bossPredict: {
            status: 'ready',
            round: msg.round,
            minDamage: min,
            maxDamage: max,
            meanDamage: mean,
            hpSharePct: Number(hpShare.toFixed(1)),
            rank: bossRes.rank ?? null,
            capWarn27w: Number(bossRes.capWarn27w ?? 0),
            capWarn30w: Number(bossRes.capWarn30w ?? 0),
            deadWarnNames: Array.isArray(bossRes.deadWarnNames) ? bossRes.deadWarnNames : [],
          },
        },
      });
    }
    return;
  }

  const built = ctx.builder.buildSpecFromSnapshot(msg.snapshot, ctx);
  if (!built?.spec) {
    (self as any).postMessage({
      id: msg.id,
      error: 'snapshot_incomplete',
    });
    return;
  }

  const { spec, playerId, unitMetaByUid, bountySpecs = [], spawns = [] } = built;
  const leaksList: number[] = [];
  const unitDeadCounts = new Map<number, { name: string; elite: boolean; dead: number }>();
  const bountyItems = (bountySpecs || []).map((b: any) => ({
    id: String(b.id),
    name: String(b.name || b.enemyId || '悬赏'),
    coin: Number(b.coin || 0),
    payout: b.payout,
    enemyId: b.enemyId,
    kind: b.kind,
    collected: 0,
  }));
  let allBountyCollected = 0;
  let sampleDiagnosis = '';

  for (let i = 0; i < seedList.length; i++) {
    if (cancelledIds.has(msg.id)) return;
    if (i > 0) {
      // Brief thermal yield between runs so mobile CPU & game UI stay cool and responsive
      await new Promise((r) => setTimeout(r, 8));
      if (cancelledIds.has(msg.id)) return;
    }
    const runRes = runSingleBattle(spec, seedList[i], ctx.ds, [playerId], () => cancelledIds.has(msg.id));
    if (!runRes) return;
    const { out, leakEvents, deathEvents, reason } = runRes;
    const pp = out?.result?.perPlayer?.[playerId];
    const counted = (pp?.leaked || []).filter((l: any) => l && l.counted !== false);
    leaksList.push(counted.length);

    if (!sampleDiagnosis && (counted.length > 0 || reason === 'timeout')) {
      sampleDiagnosis = buildShortDiagnosis(leakEvents, deathEvents, reason);
    }

    if (bountyItems.length > 0 && pp) {
      let missedAny = false;
      for (const b of bountyItems) {
        const lost =
          b.payout === 'perfect'
            ? counted.length > 0
            : missedKill(b, pp, out?.result?.unspawned, spawns);
        if (!lost) {
          b.collected += 1;
        } else {
          missedAny = true;
        }
      }
      if (!missedAny) allBountyCollected += 1;
    }

    const endAliveByUid = new Map<number, boolean>(
      (pp?.unitsEnd || []).map((u: any) => [Number(u.uid), Boolean(u.alive)]),
    );
    for (const us of pp?.unitStats || []) {
      if (us.kind !== 'op') continue;
      const uid = Number(us.uid);
      const meta = unitMetaByUid?.get?.(uid);
      if (
        meta?.commandReserveFor != null &&
        !endAliveByUid.get(uid) &&
        !us.dmg &&
        !us.kills &&
        !us.heal &&
        !us.taken &&
        !us.attacks
      ) {
        continue;
      }
      let agg = unitDeadCounts.get(uid);
      if (!agg) {
        agg = {
          name: String(meta?.name || us.name || us.defId || '干员'),
          elite: Boolean(meta?.elite ?? String(us.defId || '').endsWith('_b')),
          dead: 0,
        };
        unitDeadCounts.set(uid, agg);
      }
      if (endAliveByUid.get(uid) === false) {
        agg.dead += 1;
      }
    }
  }

  if (cancelledIds.has(msg.id)) return;

  const clearCount = leaksList.filter((x) => x === 0).length;
  const clearProb = clearCount / seeds;
  const leakProb = 1 - clearProb;
  const meanLeaks = leaksList.reduce((a, b) => a + b, 0) / seeds;

  const topDeaths = [...unitDeadCounts.values()]
    .filter((u) => u.dead > 0)
    .sort((a, b) => b.dead - a.dead)
    .slice(0, 3)
    .map((u) => ({
      name: u.name,
      deadRate: Number((u.dead / seeds).toFixed(2)),
      elite: u.elite,
    }));

  const summary =
    clearCount === seeds
      ? `${seeds}/${seeds} 遍全通`
      : clearCount === 0
        ? `${seeds} 遍均漏怪 (均漏 ${meanLeaks.toFixed(1)})`
        : `${clearCount}/${seeds} 遍通关`;

  (self as any).postMessage({
    id: msg.id,
    rawCounts: {
      seeds,
      clearCount,
      totalLeaks: leaksList.reduce((a, b) => a + b, 0),
      unitDeadList: [...unitDeadCounts.values()],
      sampleDiagnosis,
      allBountyCollected,
      bountyItems: bountyItems.map((b: any) => ({
        id: b.id,
        name: b.name,
        coin: b.coin,
        collected: b.collected,
      })),
    },
    result: {
      simPredict: {
        status: 'ready',
        round: msg.round,
        seeds,
        clearProb: Number(clearProb.toFixed(3)),
        leakProb: Number(leakProb.toFixed(3)),
        meanLeaks: Number(meanLeaks.toFixed(2)),
        topDeaths,
        summary,
      },
    },
  });
}

(self as any).onmessage = (ev: MessageEvent) => {
  const msg = ev.data;
  if (!msg) return;
  if (msg.cmd === 'cancel') {
    cancelledIds.add(msg.id);
    return;
  }
  if (msg.cmd === 'run') {
    void handleRun(msg).catch((err) => {
      (self as any).postMessage({ id: msg.id, error: String(err?.message || err) });
    });
  }
};
