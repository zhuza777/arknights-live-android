import test from 'node:test';
import assert from 'node:assert/strict';
import fs from 'node:fs';
import path from 'node:path';
import { fileURLToPath } from 'node:url';

const __dirname = path.dirname(fileURLToPath(import.meta.url));
const engineAssetsDir = path.resolve(__dirname, '../../app/src/main/assets/engine');
const dataDir = path.join(engineAssetsDir, 'data');
const upstreamRoot = '/home/zhuza/.gemini/antigravity/brain/72539c70-1e85-4350-85d1-ab1be8cec9bd/scratch/arknights-live';

test('real upstream routes-solver solves R1 route from bundled routes.json', async () => {
  const { solveRoutesForEnemy } = await import(path.join(upstreamRoot, 'ui/shared/routes-solver.ts'));
  const { MobileEngineBridge } = await import('../src/engine-bridge.ts');

  const routeData = JSON.parse(fs.readFileSync(path.join(dataDir, 'routes.json'), 'utf8'));
  const fakeState = {
    round: 1,
    phase: 'prep',
    modeId: routeData.defaultMode || Object.keys(routeData.modes || {})[0],
    gameVersion: null,
    board: [{ name: '玛恩纳', tier: 6, golden: true }],
    wave: { actions: [{ id: 'enemy_1007_slime', name: '源石虫', count: 6 }] },
  };

  const solved = solveRoutesForEnemy(routeData, fakeState, {
    enemyId: 'enemy_1007_slime',
    name: '源石虫',
    isBounty: false,
    round: 1,
  });
  assert.ok(Array.isArray(solved), 'solveRoutesForEnemy must return an array');
  assert.ok(solved.length >= 1, 'should solve at least 1 route for R1');
  assert.ok(solved[0].segments.length >= 1, 'route should contain polyline segments');

  const snapshots = [];
  const bridge = new MobileEngineBridge({
    engine: {
      current: fakeState,
      push() {
        return [];
      },
      buildSimSnapshot() {
        return {
          round: 1,
          board: [{ name: '玛恩纳', tier: 6, elite: true }],
          waveActions: [{ id: 'enemy_1007_slime', count: 6 }],
        };
      },
    },
    routeData,
    solveRoute: (rd, st, target) => solveRoutesForEnemy(rd, st, target),
    simRunner: {
      async run(req) {
        return {
          simPredict: {
            status: 'ready',
            round: req.round,
            seeds: req.seeds,
            clearProb: 0.96,
            leakProb: 0.04,
            meanLeaks: 0.05,
            topDeaths: [],
            summary: '防线稳固',
          },
        };
      },
    },
    debounceMs: 0,
    onUpdate: (s) => snapshots.push(s),
  });

  bridge.forceSim();
  await new Promise((r) => setTimeout(r, 20));
  const last = snapshots[snapshots.length - 1];
  assert.equal(last.phase, 'NORMAL_PREP');
  assert.ok(last.routes.length >= 1, 'bridge should emit normalized routes');
  assert.equal(last.simPredict.status, 'ready');
  assert.equal(last.simPredict.clearProb, 0.96);
});

test('production Vite bundle boots with Buffer polyfill, loads all data/*.json, and calls onEngineReady', async () => {
  const jsFiles = fs.readdirSync(path.join(engineAssetsDir, 'assets')).filter((f) => f.endsWith('.js'));
  assert.equal(jsFiles.length, 1, 'should have exactly one built engine bundle');
  const bundlePath = path.join(engineAssetsDir, 'assets', jsFiles[0]);

  let readyCalled = false;
  let errorMsg = null;
  const origWindow = globalThis.window;
  const origDocument = globalThis.document;
  const origFetch = globalThis.fetch;

  globalThis.MutationObserver = class {
    observe() {}
  };
  globalThis.document = {
    createElement: () => ({ relList: { supports: () => false } }),
    querySelectorAll: () => [],
  };
  globalThis.window = {
    AndroidBridge: {
      onEngineReady() {
        readyCalled = true;
      },
      onEngineUpdate() {},
      onEngineError(msg) {
        errorMsg = msg;
      },
    },
  };
  globalThis.fetch = async (url) => {
    const file = path.basename(String(url));
    const full = path.join(dataDir, file);
    if (!fs.existsSync(full)) return { ok: false, text: async () => '' };
    return { ok: true, text: async () => fs.readFileSync(full, 'utf8') };
  };

  try {
    await import(`file://${bundlePath}?t=${Date.now()}`);
    await new Promise((r) => setTimeout(r, 150));
    assert.equal(errorMsg, null, `engine should boot without error, got: ${errorMsg}`);
    assert.equal(readyCalled, true, 'onEngineReady should be called');
    assert.equal(typeof globalThis.window.mobileEngine?.pushFrame, 'function');
  } finally {
    globalThis.window = origWindow;
    globalThis.document = origDocument;
    globalThis.fetch = origFetch;
  }
});
