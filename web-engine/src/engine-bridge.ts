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

export interface SolvedRouteLike {
  motion?: string;
  isBounty?: boolean;
  label?: string;
  segments: Array<Array<{ row: number; col: number }>>;
}

export interface RouteSolverFn {
  (
    routeData: unknown,
    state: any,
    target: { enemyId: string; name: string; isBounty?: boolean; round?: number },
  ): SolvedRouteLike[];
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

export function isBossRoundState(state: any, round: number): boolean {
  if (round <= 0) return false;
  if (state?.boss?.round === round) return true;
  const normalMax = Number(state?.enemyPool?.normalMax || 13);
  return round > normalMax;
}

export function resolveMobilePhase(state: any): MobileOverlayPhase {
  if (!state) return 'IDLE';
  const round = Number(state.round || 0);
  const rawPhase = String(state.phase || '').toLowerCase();
  const isBoss = isBossRoundState(state, round);

  if (
    rawPhase === 'prematch' ||
    (round <= 0 &&
      (state.banPool?.bonds?.length ||
        state.enemyPool?.types?.length ||
        state.plannedBosses?.normal))
  ) {
    return 'OPENING';
  }
  if (round <= 0) return 'IDLE';

  if (rawPhase === 'battle' || rawPhase === 'combat' || rawPhase === 'assist') {
    return isBoss ? 'BOSS_COMBAT' : 'NORMAL_COMBAT';
  }
  if (rawPhase === 'prep' || rawPhase === 'ready' || rawPhase === 'plan' || rawPhase === 'waiting') {
    return isBoss ? 'BOSS_PREP' : 'NORMAL_PREP';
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
  private lastSimFingerprint = '';
  private lastRouteCacheKey = '';
  private cachedRoutes: Array<Record<string, unknown>> = [];
  private lastEmittedJson = '';
  private lastBossCombatEmitMs = 0;

  constructor(opts: BridgeOptions) {
    this.engine = opts.engine;
    this.routeData = opts.routeData ?? null;
    this.solveRoute = opts.solveRoute;
    this.simRunner = opts.simRunner;
    this.onUpdate = opts.onUpdate;
    this.debounceMs = opts.debounceMs ?? 900;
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
    this.lastSimFingerprint = '';
    this.lastRouteCacheKey = '';
    this.cachedRoutes = [];
    this.lastEmittedJson = '';
    this.lastBossCombatEmitMs = 0;
    this.emitSnapshot(true);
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
      this.lastSimFingerprint = '';
    }

    if (phase === 'NORMAL_COMBAT' || phase === 'BOSS_COMBAT' || phase === 'IDLE') {
      this.cancelPendingSim();
      this.lastSimFingerprint = '';
      this.emitSnapshot();
      return;
    }

    this.emitSnapshot();

    if ((phase === 'NORMAL_PREP' || phase === 'BOSS_PREP') && this.simRunner) {
      const snap = this.engine.buildSimSnapshot?.({ targetRound: round }) as any;
      if (!snap) return;

      const fingerprint = JSON.stringify({
        round,
        isBoss: phase === 'BOSS_PREP',
        seeds: this.simSeeds,
        board: snap.board,
        bonds: snap.bonds,
        waveActions: snap.waveActions,
        extraEnemies: snap.extraEnemies,
        bounties: snap.bounties,
      });
      if (!force && fingerprint === this.lastSimFingerprint) {
        return;
      }
      this.lastSimFingerprint = fingerprint;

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

  private buildFallbackSimSnapshot(state: any, round: number): Record<string, unknown> | null {
    const board = Array.isArray(state?.board) ? state.board : [];
    const actions = Array.isArray(state?.wave?.actions) ? state.wave.actions : [];
    if (!board.length && !actions.length) return null;
    return {
      round,
      board: board.map((u: any) => ({
        name: u.name || u.n || '干员',
        tier: Number(u.tier || u.lv || 3),
        elite: Boolean(u.golden || u.elite),
      })),
      waveActions: actions.map((a: any) => ({
        id: String(a.id || ''),
        count: Number(a.count || 1),
      })),
    };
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

  private emitSnapshot(force = false): void {
    const state = this.engine.current ?? {};
    const phase = resolveMobilePhase(state);
    const round = Number(state.round || 0);

    // Throttle high-frequency combat updates to max 2 Hz to save CPU & battery
    if (!force && phase === 'BOSS_COMBAT') {
      const now = Date.now();
      if (now - this.lastBossCombatEmitMs < 500) return;
      this.lastBossCombatEmitMs = now;
    }

    const openingEnemies = this.extractOpeningEnemies(state);
    const waveEnemies = this.extractWaveEnemies(state);
    const nextWave = this.extractNextWave(state, round);
    const matchWavePlan = this.extractMatchWavePlan(state);
    const roundStacks = this.extractRoundStacks(state);
    // Skip pathfinding completely during combat/idle; cache by (round, mapId, wave) in prep
    const routes =
      phase === 'NORMAL_PREP' || phase === 'BOSS_PREP'
        ? this.extractRoutesCached(state, round, waveEnemies)
        : [];
    const bossDamageBar = this.extractBossDamageBar(state, round);
    const inDecision = Boolean(state.decision && !state.decision.picked);

    const payload = {
      phase,
      round,
      statusLabel: buildStatusLabel(phase, round),
      inDecision,
      banPoolNames: [],
      openingEnemies,
      waveEnemies,
      nextWaveRound: nextWave.round,
      nextWaveTypeName: nextWave.typeName,
      nextWaveEnemies: nextWave.enemies,
      matchWavePlan,
      roundStacks,
      simPredict: this.lastSimPredict,
      bossPredict: this.lastBossPredict,
      bossDamageBar,
      routes,
    };

    const json = JSON.stringify(payload);
    if (!force && json === this.lastEmittedJson) {
      return;
    }
    this.lastEmittedJson = json;
    this.onUpdate(payload);
  }

  private extractRoutesCached(
    state: any,
    round: number,
    waveEnemies: Array<Record<string, unknown>>,
  ): Array<Record<string, unknown>> {
    const mapId = String(state?.mapId || '');
    const key = `${round}|${mapId}|${waveEnemies.map((e) => `${e.id}:${e.isBounty ? 1 : 0}`).join(',')}`;
    if (key === this.lastRouteCacheKey) {
      return this.cachedRoutes;
    }
    this.lastRouteCacheKey = key;
    this.cachedRoutes = this.extractRoutes(state, waveEnemies);
    return this.cachedRoutes;
  }

  private extractOpeningEnemies(state: any): Array<Record<string, unknown>> {
    const out: Array<Record<string, unknown>> = [];
    const types = state?.enemyPool?.types;
    if (Array.isArray(types)) {
      for (const t of types) {
        if (!t?.name) continue;
        out.push({
          id: String(t.code || t.name),
          name: String(t.name),
          count: Number(t.max || 1),
          isBounty: false,
          isBoss: false,
        });
      }
    }
    if (state?.plannedBosses?.normal?.name) {
      out.push({
        id: String(state.plannedBosses.normal.enemyId || state.plannedBosses.normal.id || 'boss'),
        name: String(state.plannedBosses.normal.name),
        count: 1,
        isBounty: false,
        isBoss: true,
      });
    }
    if (state?.plannedBosses?.hidden?.name) {
      out.push({
        id: String(state.plannedBosses.hidden.enemyId || state.plannedBosses.hidden.id || 'hidden_boss'),
        name: String(state.plannedBosses.hidden.name),
        count: 1,
        isBounty: false,
        isBoss: true,
      });
    }
    return out;
  }

  private extractWaveEnemies(state: any): Array<Record<string, unknown>> {
    const out: Array<Record<string, unknown>> = [];
    const enemies = Array.isArray(state?.wave?.enemies) && state.wave.enemies.length
      ? state.wave.enemies
      : state?.wave?.actions;
    if (Array.isArray(enemies)) {
      for (const a of enemies) {
        const id = String(a.id || a.enemyId || '');
        if (!id) continue;
        out.push({
          id,
          name: String(a.name || id),
          count: Number(a.count || 1),
          isBounty: false,
          isBoss: Boolean(a.isBoss),
        });
      }
    }
    const extras = state?.extraEnemies;
    const seenBountyIds = new Set<string>();
    if (Array.isArray(extras)) {
      for (const e of extras) {
        const id = String(e.id || '');
        if (!id) continue;
        seenBountyIds.add(id);
        out.push({
          id,
          name: String(e.name || id),
          count: Number(e.count || 1),
          isBounty: true,
          isBoss: false,
        });
      }
    }
    const activeBounty = state?.bounty;
    if (
      activeBounty &&
      Number(activeBounty.until || 0) >= Number(state?.round || 0) &&
      activeBounty.enemyId &&
      !seenBountyIds.has(String(activeBounty.enemyId))
    ) {
      out.push({
        id: String(activeBounty.enemyId),
        name: String(activeBounty.name || activeBounty.enemyId),
        count: Number(activeBounty.count || 1),
        isBounty: true,
        isBoss: false,
      });
    }
    return out;
  }

  private isAirEnemy(id: string, name: string): boolean {
    const flyList = (this.routeData as any)?.flyEnemies;
    if (Array.isArray(flyList) && flyList.includes(id)) return true;
    return /无人机|飞|空|鹰|鸟|艇|浮游/.test(name);
  }

  private extractMatchWavePlan(state: any): Array<Record<string, unknown>> {
    const out: Array<Record<string, unknown>> = [];
    const plan = Array.isArray(state?.wavePlan) ? state.wavePlan : [];
    const normalMax = Number(state?.enemyPool?.normalMax || 13);

    for (const w of plan) {
      const r = Number(w?.round || 0);
      if (r <= 0) continue;
      const rawList = Array.isArray(w.enemies) && w.enemies.length ? w.enemies : w.actions || [];
      let hasAir = false;
      const enemies = rawList.map((e: any) => {
        const id = String(e.id || e.enemyId || '');
        const name = String(e.name || id || '敌人');
        const isAir = this.isAirEnemy(id, name);
        if (isAir) hasAir = true;
        return {
          id,
          name,
          count: Number(e.count || 1),
          isBounty: false,
          isBoss: Boolean(e.isBoss || r > normalMax),
          isAir,
        };
      });
      if (!enemies.length) continue;
      out.push({
        round: r,
        typeName: String(w.enemyTypeName || ''),
        hasAir,
        isBoss: r > normalMax,
        enemies,
      });
    }

    const hasBossRow = out.some((row) => row.isBoss);
    if (!hasBossRow && state?.plannedBosses?.normal?.name) {
      out.push({
        round: normalMax + 1,
        typeName: 'Boss',
        hasAir: false,
        isBoss: true,
        enemies: [
          {
            id: String(state.plannedBosses.normal.enemyId || 'boss'),
            name: String(state.plannedBosses.normal.name),
            count: 1,
            isBounty: false,
            isBoss: true,
            isAir: false,
          },
        ],
      });
    }

    return out.sort((a, b) => Number(a.round) - Number(b.round));
  }

  private extractNextWave(
    state: any,
    round: number,
  ): { round: number; typeName: string; enemies: Array<Record<string, unknown>> } {
    const targetRound = round > 0 ? round + 1 : 1;
    const plan = Array.isArray(state?.wavePlan) ? state.wavePlan : [];
    const next = plan.find((w: any) => Number(w?.round) === targetRound);
    if (next) {
      const list = Array.isArray(next.enemies) && next.enemies.length ? next.enemies : next.actions || [];
      const mapped = list.map((e: any) => ({
        id: String(e.id || e.enemyId || ''),
        name: String(e.name || e.id || '敌人'),
        count: Number(e.count || 1),
        isBounty: false,
        isBoss: Boolean(e.isBoss),
      }));
      const activeBounty = state?.bounty;
      if (activeBounty && Number(activeBounty.until || 0) >= targetRound && activeBounty.enemyId) {
        mapped.push({
          id: String(activeBounty.enemyId),
          name: String(activeBounty.name || activeBounty.enemyId),
          count: Number(activeBounty.count || 1),
          isBounty: true,
          isBoss: false,
        });
      }
      return {
        round: targetRound,
        typeName: String(next.enemyTypeName || ''),
        enemies: mapped,
      };
    }

    const normalMax = Number(state?.enemyPool?.normalMax || 13);
    if (targetRound > normalMax && state?.plannedBosses?.normal?.name) {
      return {
        round: targetRound,
        typeName: 'Boss',
        enemies: [
          {
            id: String(state.plannedBosses.normal.enemyId || 'boss'),
            name: String(state.plannedBosses.normal.name),
            count: 1,
            isBounty: false,
            isBoss: true,
          },
        ],
      };
    }

    return { round: targetRound, typeName: '', enemies: [] };
  }

  private extractRoundStacks(state: any): Array<Record<string, unknown>> {
    const byId = new Map<string, { id: string; name: string; delta: number; total: number }>();
    const covenants = Array.isArray(state?.covenants) ? state.covenants : [];
    const covTotals = new Map<string, { name: string; total: number }>();
    for (const c of covenants) {
      if (c?.id) {
        covTotals.set(String(c.id), {
          name: String(c.name || c.id),
          total: Number(c.stackCount ?? 0),
        });
      }
    }

    const addGains = (list: any) => {
      if (!Array.isArray(list)) return;
      for (const g of list) {
        const id = String(g.bondId || g.id || '');
        const delta = Number(g.layers ?? g.delta ?? g.gain ?? 0);
        if (!id || delta <= 0) continue;
        const cov = covTotals.get(id);
        const existing = byId.get(id);
        if (existing) {
          existing.delta += delta;
        } else {
          byId.set(id, {
            id,
            name: String(g.bondName || g.name || cov?.name || id),
            delta,
            total: cov?.total ?? Number(g.total ?? 0),
          });
        }
      }
    };

    addGains(state?.predictedLayers?.prepEnd);
    addGains(state?.predictedLayers?.prepStart);

    if (byId.size > 0) {
      return [...byId.values()].slice(0, 6);
    }

    return covenants
      .filter((c: any) => c?.active && c?.stack && Number(c.stackCount ?? 0) > 0)
      .slice(0, 6)
      .map((c: any) => ({
        id: String(c.id),
        name: String(c.name || c.id),
        delta: 0,
        total: Number(c.stackCount ?? 0),
      }));
  }

  private extractBossDamageBar(state: any, round: number): Record<string, unknown> | null {
    if (!isBossRoundState(state, round)) return null;
    const dmgArr = Array.isArray(state.damage) ? state.damage : [];
    const cur = dmgArr.find((d: any) => d.round === round);
    if (!cur) return null;

    const mySeat = Number(state.mySeat ?? 1);
    const dpsSec = typeof cur.dpsSeconds === 'number' && cur.dpsSeconds > 0.5 ? cur.dpsSeconds : null;
    const bossMaxHp = Number(cur.bossMaxHp ?? cur.maxHp ?? 0);

    const nickBySeat = new Map<number, string>();
    if (Array.isArray(state.players)) {
      for (const p of state.players) {
        if (p?.seat != null && p?.profile?.nick) {
          nickBySeat.set(Number(p.seat), String(p.profile.nick));
        }
      }
    }

    const rawPlayers = Array.isArray(cur.players) ? cur.players : [];
    const activePlayers = rawPlayers
      .filter((p: any) => p && (typeof p.damage === 'number' && p.damage > 0 || p.seat === mySeat))
      .map((p: any) => ({
        seat: Number(p.seat || 0),
        damage: Math.max(0, Math.round(Number(p.damage ?? 0))),
        isSelf: Number(p.seat) === mySeat,
        nick: nickBySeat.get(Number(p.seat)) || `${p.seat}P`,
      }))
      .sort((a: any, b: any) => b.damage - a.damage || a.seat - b.seat);

    const teamTotalDamage = activePlayers.reduce((sum: number, p: any) => sum + p.damage, 0);

    const players = activePlayers.map((p: any) => ({
      seat: p.seat,
      nick: p.nick,
      isSelf: p.isSelf,
      damage: p.damage,
      dps: dpsSec ? Math.round(p.damage / dpsSec) : 0,
      teamPct: teamTotalDamage > 0 ? Number(((p.damage / teamTotalDamage) * 100).toFixed(1)) : 0,
      poolPct: bossMaxHp > 0 ? Number(Math.min(100, (p.damage / bossMaxHp) * 100).toFixed(1)) : 0,
    }));

    const meIdx = players.findIndex((p: any) => p.isSelf);
    const me = meIdx >= 0 ? players[meIdx] : null;
    const currentDamage = me?.damage ?? Number(cur.totalDamage ?? 0);
    const hpSharePct = bossMaxHp > 0 ? Math.min(100, (currentDamage / bossMaxHp) * 100) : 0;

    const rawOps = Array.isArray(cur.operators) ? cur.operators : [];
    const seatTotalMap = new Map<number, number>(players.map((p: any) => [p.seat, p.damage]));
    const myOps = rawOps.filter((o: any) => Number(o?.seat) === mySeat && Number(o?.damage) > 0);
    const opPool = myOps.length > 0 ? myOps : rawOps.filter((o: any) => Number(o?.damage) > 0);

    const operators = opPool
      .slice()
      .sort((a: any, b: any) => Number(b.damage || 0) - Number(a.damage || 0))
      .slice(0, 6)
      .map((o: any) => {
        const seat = Number(o.seat ?? mySeat);
        const dmg = Math.max(0, Math.round(Number(o.damage || 0)));
        const seatTotal = seatTotalMap.get(seat) || currentDamage || teamTotalDamage;
        return {
          seat,
          isSelf: seat === mySeat,
          name: String(o.name || '干员'),
          damage: dmg,
          dps: dpsSec ? Math.round(dmg / dpsSec) : 0,
          seatPct: seatTotal > 0 ? Number(((dmg / seatTotal) * 100).toFixed(1)) : 0,
          teamPct: teamTotalDamage > 0 ? Number(((dmg / teamTotalDamage) * 100).toFixed(1)) : 0,
        };
      });

    return {
      round,
      currentDamage,
      bossMaxHp,
      teamTotalDamage,
      dpsSeconds: dpsSec ? Number(dpsSec.toFixed(1)) : 0,
      hpSharePct: Number(hpSharePct.toFixed(1)),
      rank: meIdx >= 0 ? meIdx + 1 : null,
      players,
      operators,
    };
  }

  private extractRoutes(
    state: any,
    waveEnemies: Array<Record<string, unknown>>,
  ): Array<Record<string, unknown>> {
    if (!this.solveRoute || !this.routeData || !waveEnemies.length) return [];
    const out: Array<Record<string, unknown>> = [];
    const seenGeom = new Set<string>();
    for (const enemy of waveEnemies) {
      const id = String(enemy.id || '');
      const name = String(enemy.name || id);
      if (!id) continue;
      const isBounty = Boolean(enemy.isBounty);
      const solvedList = this.solveRoute(this.routeData, state, {
        enemyId: id,
        name,
        isBounty,
        round: Number(state.round || 0),
      });
      if (!Array.isArray(solvedList)) continue;
      for (const solved of solvedList) {
        if (!Array.isArray(solved?.segments)) continue;
        for (const seg of solved.segments) {
          if (!Array.isArray(seg) || seg.length < 2) continue;
          const points = seg.map((pt) => ({
            u: Math.max(-0.1, Math.min(1.1, (pt.col - 2 + 0.5) / 9)),
            v: Math.max(-0.1, Math.min(1.1, (5 - pt.row + 0.5) / 4)),
          }));
          const key = `${isBounty ? 'B' : 'N'}:${points.map((p) => `${p.u.toFixed(2)},${p.v.toFixed(2)}`).join('|')}`;
          if (seenGeom.has(key)) continue;
          seenGeom.add(key);
          out.push({
            enemyId: id,
            enemyName: name,
            isBounty,
            points,
          });
        }
      }
    }
    return out;
  }
}
