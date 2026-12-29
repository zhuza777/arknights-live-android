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
          enemyTypes: [{ id: 'e1', name: '重装防御者', count: 2 }],
        };
      } else if (frame.msg === 306) {
        engine.current = {
          phase: 'prep',
          round: 3,
          bonds: [{ id: 'b1', name: '精准', delta: 2, layers: 6 }],
          wave: { enemies: [{ id: 'e1', name: '源石虫', count: 5, isBounty: false }] },
        };
      } else if (frame.msg === 340) {
        engine.current = { phase: 'battle', round: 3 };
      } else if (frame.msg === 350) {
        engine.current = { phase: 'prep', round: 14 };
      }
      return [];
    },
    buildSimSnapshot() {
      return { round: engine.current.round, board: [{ tier: 6, elite: true }] };
    },
    frames,
  };
  return engine;
}

test('resolveMobilePhase distinguishes opening, normal prep/combat, boss prep/combat', () => {
  assert.equal(resolveMobilePhase({ phase: 'prematch', round: 0, enemyTypes: [{}] }), 'OPENING');
  assert.equal(resolveMobilePhase({ phase: 'prep', round: 5 }), 'NORMAL_PREP');
  assert.equal(resolveMobilePhase({ phase: 'battle', round: 5 }), 'NORMAL_COMBAT');
  assert.equal(resolveMobilePhase({ phase: 'prep', round: 14 }), 'BOSS_PREP');
  assert.equal(resolveMobilePhase({ phase: 'battle', round: 15 }), 'BOSS_COMBAT');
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

  // Two rapid prep frames within debounce window -> only 1 sim job
  const b64 = Buffer.from([1, 2, 3]).toString('base64');
  bridge.pushFrame(100, 's2c', 306, b64, 6101);
  bridge.pushFrame(110, 's2c', 306, b64, 6101);
  assert.equal(engine.frames.length, 2);
  assert.deepEqual([...engine.frames[0].data], [1, 2, 3]);

  await new Promise((r) => setTimeout(r, 55));
  assert.equal(startedJobs.length, 1);

  // Transition to combat before sim finishes -> cancels in-flight sim and ignores stale result
  bridge.pushFrame(200, 's2c', 340, b64, 6101);
  assert.equal(cancelledJobs.length, 1);
  resolveSim({ simPredict: { status: 'ready', clearProb: 0.95 } });
  await new Promise((r) => setTimeout(r, 10));

  const last = updates[updates.length - 1];
  assert.equal(last.phase, 'NORMAL_COMBAT');
  assert.equal(last.simPredict?.status, 'running'); // stale ready result was discarded
});
