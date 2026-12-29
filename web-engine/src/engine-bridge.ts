export type MobileOverlayPhase =
  | 'IDLE'
  | 'OPENING'
  | 'NORMAL_PREP'
  | 'NORMAL_COMBAT'
  | 'BOSS_PREP'
  | 'BOSS_COMBAT';

export interface SimRunRequest {
  id: number;
  round: number;
  isBoss: boolean;
  seeds: number;
  snapshot: unknown;
}

export interface SimRunner {
  run(req: SimRunRequest): Promise<{
    simPredict?: Record<string, unknown> | null;
    bossPredict?: Record<string, unknown> | null;
  }>;
  cancel?(id: number): void;
}

export interface LiveEngineLike {
  current: any;
  push(frame: { t: number; dir: 'c2s' | 's2c'; msg: number; data: Uint8Array }): unknown[];
  buildSimSnapshot?(opts?: { seat?: number; targetRound?: number }): unknown | null;
}

export interface RouteSolverFn {
  (routeData: unknown, state: any, enemyId: string, isBounty: boolean): {
    segments: Array<Array<{ row: number; col: number }>>;
    isBounty: boolean;
  } | null;
}

export interface BridgeOptions {
  engine: LiveEngineLike;
  routeData?: unknown;
  solveRoute?: RouteSolverFn;
  simRunner?: SimRunner;
  onUpdate: (snapshot: Record<string, unknown>) => void;
  debounceMs?: number;
  simSeeds?: number;
  decodeBase64?: (b64: string) => Uint8Array;
}

export function resolveMobilePhase(state: any): MobileOverlayPhase {
  if (!state) return 'IDLE';
  const round = Number(state.round || 0);
  const rawPhase = String(state.phase || '').toLowerCase();
  const isBossRound = round === 14 || round === 15;

  if (rawPhase === 'prematch' || (round <= 0 && (state.banPool?.bonds?.length || state.enemyTypes?.length))) {
    return 'OPENING';
  }
  if (round <= 0) return 'IDLE';

  if (rawPhase === 'battle' || rawPhase === 'combat') {
    return isBossRound ? 'BOSS_COMBAT' : 'NORMAL_COMBAT';
  }
  if (rawPhase === 'prep' || rawPhase === 'ready' || rawPhase === 'plan') {
    return isBossRound ? 'BOSS_PREP' : 'NORMAL_PREP';
  }
  return 'IDLE';
}

function buildStatusLabel(phase: MobileOverlayPhase, round: number): string {
  switch (phase) {
    case 'OPENING':
      return '开局敌情';
    case 'NORMAL_PREP':
      return `R${round} 休整`;
    case 'NORMAL_COMBAT':
      return `R${round} 作战`;
    case 'BOSS_PREP':
      return `R${round} Boss 休整`;
    case 'BOSS_COMBAT':
      return `R${round} Boss 作战`;
    default:
      return '待机';
  }
}

export class MobileEngineBridge {
  private readonly engine: LiveEngineLike;
  private readonly routeData: unknown;
  private readonly solveRoute?: RouteSolverFn;
  private readonly simRunner?: SimRunner;
  private readonly onUpdate: (snapshot: Record<string, unknown>) => void;
  private readonly debounceMs: number;
  private readonly decodeB64: (b64: string) => Uint8Array;

  private simSeeds: number;
  private simJobSeq = 0;
  private activeSimId: number | null = null;
  private debounceTimer: ReturnType<typeof setTimeout> | null = null;
  private lastSimPredict: Record<string, unknown> | null = null;
  private lastBossPredict: Record<string, unknown> | null = null;
  private lastSimRound = -1;

  constructor(opts: BridgeOptions) {
    this.engine = opts.engine;
    this.routeData = opts.routeData ?? null;
    this.solveRoute = opts.solveRoute;
    this.simRunner = opts.simRunner;
    this.onUpdate = opts.onUpdate;
    this.debounceMs = opts.debounceMs ?? 400;
    this.simSeeds = opts.simSeeds ?? 12;
    this.decodeB64 =
      opts.decodeBase64 ??
      ((b64: string) => {
        if (typeof Buffer !== 'undefined') return Buffer.from(b64, 'base64');
        const bin = atob(b64);
        const arr = new Uint8Array(bin.length);
        for (let i = 0; i < bin.length; i++) arr[i] = bin.charCodeAt(i);
        return arr;
      });
  }

  setSimSeeds(seeds: number): void {
    this.simSeeds = Math.max(4, Math.min(48, Math.round(seeds)));
  }

  pushFrame(t: number, dir: 'c2s' | 's2c', msg: number, dataB64: string, _port: number): void {
    const data = this.decodeB64(dataB64);
    this.engine.push({ t, dir, msg, data });
    this.syncStateAndScheduleSim(false);
  }

  forceSim(): void {
    this.syncStateAndScheduleSim(true);
  }

  reset(): void {
    this.cancelPendingSim();
    this.lastSimPredict = null;
    this.lastBossPredict = null;
    this.lastSimRound = -1;
    this.emitSnapshot();
  }

  private cancelPendingSim(): void {
    if (this.debounceTimer != null) {
      clearTimeout(this.debounceTimer);
      this.debounceTimer = null;
    }
    if (this.activeSimId != null) {
      this.simRunner?.cancel?.(this.activeSimId);
      this.activeSimId = null;
    }
  }

  private syncStateAndScheduleSim(force: boolean): void {
    const state = this.engine.current;
    const phase = resolveMobilePhase(state);
    const round = Number(state?.round || 0);

    if (round !== this.lastSimRound) {
      this.cancelPendingSim();
      this.lastSimPredict = null;
      this.lastBossPredict = null;
      this.lastSimRound = round;
    }

    if (phase === 'NORMAL_COMBAT' || phase === 'BOSS_COMBAT' || phase === 'IDLE') {
      this.cancelPendingSim();
      this.emitSnapshot();
      return;
    }

    this.emitSnapshot();

    if ((phase === 'NORMAL_PREP' || phase === 'BOSS_PREP') && this.simRunner) {
      const snap = this.engine.buildSimSnapshot?.({ targetRound: round });
      if (!snap) return;

      if (this.debounceTimer != null) {
        clearTimeout(this.debounceTimer);
        this.debounceTimer = null;
      }

      const dispatch = () => {
        this.debounceTimer = null;
        this.dispatchSim(round, phase === 'BOSS_PREP', snap);
      };

      if (force || this.debounceMs <= 0) {
        dispatch();
      } else {
        this.debounceTimer = setTimeout(dispatch, this.debounceMs);
      }
    }
  }

  private dispatchSim(round: number, isBoss: boolean, simSnap: unknown): void {
    if (!this.simRunner) return;
    if (this.activeSimId != null) {
      this.simRunner.cancel?.(this.activeSimId);
    }
    const jobId = ++this.simJobSeq;
    this.activeSimId = jobId;

    if (isBoss) {
      this.lastBossPredict = {
        status: 'running',
        round,
        minDamage: 0,
        maxDamage: 0,
        meanDamage: 0,
        hpSharePct: 0,
        progressText: '正在推演 Boss 总伤…',
      };
    } else {
      this.lastSimPredict = {
        status: 'running',
        round,
        seeds: this.simSeeds,
        clearProb: 0,
        leakProb: 0,
        meanLeaks: 0,
        topDeaths: [],
        summary: '正在推演…',
      };
    }
    this.emitSnapshot();

    void this.simRunner
      .run({ id: jobId, round, isBoss, seeds: this.simSeeds, snapshot: simSnap })
      .then((res) => {
        const curPhase = resolveMobilePhase(this.engine.current);
        const curRound = Number(this.engine.current?.round || 0);
        if (this.activeSimId !== jobId || curRound !== round) return;
        if (curPhase !== 'NORMAL_PREP' && curPhase !== 'BOSS_PREP') return;

        this.activeSimId = null;
        if (res.simPredict !== undefined) this.lastSimPredict = res.simPredict;
        if (res.bossPredict !== undefined) this.lastBossPredict = res.bossPredict;
        this.emitSnapshot();
      })
      .catch(() => {
        if (this.activeSimId === jobId) {
          this.activeSimId = null;
        }
      });
  }

  private emitSnapshot(): void {
    const state = this.engine.current ?? {};
    const phase = resolveMobilePhase(state);
    const round = Number(state.round || 0);

    const banPoolNames: string[] = Array.isArray(state.banPool?.bonds)
      ? state.banPool.bonds.map((b: any) => String(b.name || b.id || '')).filter(Boolean)
      : [];

    const openingEnemies = this.extractOpeningEnemies(state);
    const waveEnemies = this.extractWaveEnemies(state);
    const roundStacks = this.extractRoundStacks(state);
    const routes = this.extractRoutes(state, waveEnemies);
    const bossDamageBar = this.extractBossDamageBar(state, round);

    this.onUpdate({
      phase,
      round,
      statusLabel: buildStatusLabel(phase, round),
      banPoolNames,
      openingEnemies,
      waveEnemies,
      roundStacks,
      simPredict: this.lastSimPredict,
      bossPredict: this.lastBossPredict,
      bossDamageBar,
      routes,
    });
  }

  private extractOpeningEnemies(state: any): Array<Record<string, unknown>> {
    const list = state.enemyTypes || state.modeEnemies || [];
    if (!Array.isArray(list)) return [];
    return list.slice(0, 12).map((e: any) => ({
      id: String(e.id || e.enemyId || ''),
      name: String(e.name || e.id || '未知敌人'),
      count: Number(e.count || 1),
      isBounty: Boolean(e.isBounty || e.bounty),
      isBoss: Boolean(e.isBoss || e.boss),
    }));
  }

  private extractWaveEnemies(state: any): Array<Record<string, unknown>> {
    const wave = state.wave?.enemies || state.enemies || [];
    if (!Array.isArray(wave)) return [];
    return wave.map((e: any) => ({
      id: String(e.id || e.enemyId || ''),
      name: String(e.name || e.id || '敌人'),
      count: Number(e.count || 1),
      isBounty: Boolean(e.isBounty || e.extra),
      isBoss: Boolean(e.isBoss),
    }));
  }

  private extractRoundStacks(state: any): Array<Record<string, unknown>> {
    const gains = state.attribution?.roundGains || state.roundLayerGains || [];
    if (Array.isArray(gains) && gains.length) {
      return gains.slice(0, 6).map((g: any) => ({
        id: String(g.id || g.bondId || ''),
        name: String(g.name || g.id || ''),
        delta: Number(g.delta || g.gain || 0),
        total: Number(g.total || g.layers || 0),
      }));
    }
    const bonds = state.bonds || [];
    if (!Array.isArray(bonds)) return [];
    return bonds
      .filter((b: any) => Number(b.delta || b.roundGain || 0) > 0)
      .slice(0, 6)
      .map((b: any) => ({
        id: String(b.id || ''),
        name: String(b.name || b.id || ''),
        delta: Number(b.delta || b.roundGain || 0),
        total: Number(b.layers || b.stack || 0),
      }));
  }

  private extractBossDamageBar(state: any, round: number): Record<string, unknown> | null {
    if (round !== 14 && round !== 15) return null;
    const dmgArr = Array.isArray(state.damage) ? state.damage : [];
    const cur = dmgArr.find((d: any) => d.round === round);
    if (!cur) return null;
    const mySeat = state.mySeat ?? 1;
    const me = Array.isArray(cur.players) ? cur.players.find((p: any) => p.seat === mySeat) : null;
    const currentDamage = Number(me?.damage ?? cur.totalDamage ?? 0);
    const bossMaxHp = Number(cur.bossMaxHp ?? cur.maxHp ?? 0);
    const hpSharePct = bossMaxHp > 0 ? Math.min(100, (currentDamage / bossMaxHp) * 100) : 0;
    return {
      round,
      currentDamage,
      bossMaxHp,
      hpSharePct,
      rank: me?.rank ?? null,
    };
  }

  private extractRoutes(
    state: any,
    waveEnemies: Array<Record<string, unknown>>,
  ): Array<Record<string, unknown>> {
    if (!this.solveRoute || !this.routeData || !waveEnemies.length) return [];
    const out: Array<Record<string, unknown>> = [];
    const seen = new Set<string>();
    for (const enemy of waveEnemies) {
      const id = String(enemy.id || '');
      if (!id || seen.has(id)) continue;
      seen.add(id);
      const isBounty = Boolean(enemy.isBounty);
      const solved = this.solveRoute(this.routeData, state, id, isBounty);
      if (!solved || !Array.isArray(solved.segments)) continue;
      for (const seg of solved.segments) {
        if (seg.length < 2) continue;
        const points = seg.map((pt) => ({
          u: Math.max(0, Math.min(1, (pt.col - 2) / 9)),
          v: Math.max(0, Math.min(1, (5 - pt.row) / 4)),
        }));
        out.push({
          enemyId: id,
          enemyName: String(enemy.name || id),
          isBounty,
          points,
        });
      }
    }
    return out;
  }
}
