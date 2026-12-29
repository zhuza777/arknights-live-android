import test from 'node:test';
import assert from 'node:assert/strict';
import { MobileEngineBridge, resolveMobilePhase } from '../src/engine-bridge.ts';

function createFakeEngine() {
  const frames = [];
  const engine = {
    current: { phase: 'idle', round: 0 },
    push(frame) {
      frames.push(frame);
      if (frame.msg === 300) {
        engine.current = {
          phase: 'prematch',
          round: 0,
          enemyPool: { normalMax: 8, types: [{ code: 'A', name: '重装防线', max: 3 }] },
        };
      } else if (frame.msg === 306) {
        engine.current = {
          phase: 'prep',
          round: 3,
          enemyPool: { normalMax: 8, types: [] },
          board: [{ name: '玛恩纳', tier: 6, golden: true }],
          covenants: [{ id: 'b1', name: '精准', active: true, stack: true, stackCount: 6 }],
          predictedLayers: { prepEnd: [{ bondId: 'b1', bondName: '精准', layers: 2 }], prepStart: [] },
          wave: { actions: [{ id: 'enemy_1001', name: '源石虫', count: 5 }] },
        };
      } else if (frame.msg === 340) {
        engine.current = { phase: 'battle', round: 3, enemyPool: { normalMax: 8, types: [] } };
      } else if (frame.msg === 350) {
        engine.current = { phase: 'prep', round: 9, enemyPool: { normalMax: 8, types: [] } };
      }
      return [];
    },
    buildSimSnapshot() {
      return { round: engine.current.round, board: [{ tier: 6, elite: true }], waveActions: [{ id: 'enemy_1001', count: 5 }] };
    },
    frames,
  };
  return engine;
}

test('resolveMobilePhase handles standard R14/15 boss and Fast-mode R9 boss', () => {
  assert.equal(resolveMobilePhase({ phase: 'prematch', round: 0, enemyPool: { types: [{}] } }), 'OPENING');
  assert.equal(resolveMobilePhase({ phase: 'prep', round: 5, enemyPool: { normalMax: 13 } }), 'NORMAL_PREP');
  assert.equal(resolveMobilePhase({ phase: 'battle', round: 5, enemyPool: { normalMax: 13 } }), 'NORMAL_COMBAT');
  assert.equal(resolveMobilePhase({ phase: 'prep', round: 14, enemyPool: { normalMax: 13 } }), 'BOSS_PREP');
  assert.equal(resolveMobilePhase({ phase: 'prep', round: 9, enemyPool: { normalMax: 8 } }), 'BOSS_PREP');
  assert.equal(resolveMobilePhase({ phase: 'battle', round: 9, enemyPool: { normalMax: 8 } }), 'BOSS_COMBAT');
});

test('extracts routes from SolvedEnemyRoute[] array and predicted round stacks', () => {
  const engine = createFakeEngine();
  const updates = [];
  const bridge = new MobileEngineBridge({
    engine,
    routeData: { mock: true },
    solveRoute: () => [
      {
        motion: 'walk',
        isBounty: false,
        segments: [[{ row: 5, col: 10 }, { row: 2, col: 2 }]],
      },
    ],
    onUpdate: (snap) => updates.push(snap),
  });

  const b64 = Buffer.from([1, 2, 3]).toString('base64');
  bridge.pushFrame(100, 's2c', 306, b64, 6101);

  const last = updates[updates.length - 1];
  assert.equal(last.phase, 'NORMAL_PREP');
  assert.equal(last.routes.length, 1);
  assert.equal(last.roundStacks.length, 1);
  assert.equal(last.roundStacks[0].name, '精准');
  assert.equal(last.roundStacks[0].delta, 2);
});

test('debounces rapid prep frames into one sim dispatch and cancels on combat start', async () => {
  const engine = createFakeEngine();
  const updates = [];
  const startedJobs = [];
  const cancelledJobs = [];
  let resolveSim = null;

  const bridge = new MobileEngineBridge({
    engine,
    debounceMs: 30,
    simSeeds: 12,
    simRunner: {
      run(req) {
        startedJobs.push(req);
        return new Promise((resolve) => {
          resolveSim = resolve;
        });
      },
      cancel(id) {
        cancelledJobs.push(id);
      },
    },
    onUpdate: (snap) => updates.push(snap),
  });

  const b64 = Buffer.from([1, 2, 3]).toString('base64');
  bridge.pushFrame(100, 's2c', 306, b64, 6101);
  bridge.pushFrame(110, 's2c', 306, b64, 6101);
  assert.equal(engine.frames.length, 2);

  await new Promise((r) => setTimeout(r, 55));
  assert.equal(startedJobs.length, 1);

  bridge.pushFrame(200, 's2c', 340, b64, 6101);
  assert.equal(cancelledJobs.length, 1);
  resolveSim({ simPredict: { status: 'ready', clearProb: 0.95 } });
  await new Promise((r) => setTimeout(r, 10));

  const last = updates[updates.length - 1];
  assert.equal(last.phase, 'NORMAL_COMBAT');
  assert.equal(last.simPredict?.status, 'running');
});
