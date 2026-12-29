# Arknights Live Android APK Implementation Plan

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development (recommended) or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** Build a lightweight, rootless Android APK porting `c-x-b/arknights-live` v0.4.0 to phones and tablets, featuring passive local `VpnService` capture for CN Official & Bilibili clients, phase-aware translucent floating HUD with PC-style minimize (`—`), full-screen click-through board path projection with 4-corner calibration, and an independent iOS-style AssistiveTouch control ball, then install and verify it on the user's connected Samsung tablet.

**Architecture:** A Kotlin Android shell handles local `VpnService` per-app packet forwarding/mirroring (TCP `6000-6009` room + `6100-6109` battle) and three native `WindowManager` overlays (`PathOverlayWindow`, `FunctionOverlayWindow`, `ControlBallWindow`). A background headless `WebView` + 2-worker `WebWorker` pool runs the bundled v0.4.0 TypeScript `LiveEngine` and `Stronghold-Protocol` 30Hz headless simulator, pushing compact JSON state and normalized board routes back to Kotlin via `JavascriptInterface`.

**Tech Stack:** Kotlin (Android SDK 34, minSdk 26, Gradle 8.x, Coroutines, ViewBinding), TypeScript + Vite (bundling `src/engine`, `ui/shared/board-projection.ts`, `ui/shared/routes-solver.ts`, `vendor/stronghold-sim`), JUnit 5 / Robolectric / Node test runner, ADB (`adb install`).

**Spec:** `docs/superpowers/specs/2026-12-29-arknights-live-android-design.md`

## Global Constraints

- Android `minSdk = 26`, `targetSdk = 34`, package `com.arknightslive.android`, license GPL-3.0-or-later.
- Target game packages: `com.hypergryph.arknights` (Official) and `com.hypergryph.arknights.bilibili` (Bilibili); gracefully skip whichever is not installed.
- Pure passive read-only capture via local `VpnService` (`addAllowedApplication` + `protect()`); never install root certs, never MITM HTTPS, never write `.jsonl` match recordings, never record screen/video, never include Studio replay or Skland modules.
- TCP frame wire format (from v0.4.0 `src/live/flows.ts`): 4-byte big-endian `len` (`<= 65536`), 4-byte big-endian `msg`, followed by `len` bytes of payload (total `8 + len`).
- Phase-aware visibility: Opening 5s enemy overview (auto-dismiss), Normal prep (R1–R13: leak risk + operator death rate + round covenant stacks + paths), Normal combat (auto-collapse panel + hide paths), Boss prep (R14–R15: hide stacks, show ONLY Boss total damage prediction), Boss combat (slim single-line Boss damage bar), Idle (hide functional panel & paths).
- Path projection overlay MUST be 100% click-through (`FLAG_NOT_FOCUSABLE | FLAG_NOT_TOUCHABLE`) outside calibration mode.
- Default mobile simulation budget: 2 WebWorkers, 12 seeds (configurable: 8 / 12 / 24), 400ms prep debounce, cancel in-flight prep sim on combat start.

## Review Focus

- **Both game packages absent on test device**: `LocalVpnService` must not throw `PackageManager.NameNotFoundException` when neither Official nor Bilibili Arknights is installed (e.g., during smoke test on tablet); it must report a clear UI status and still allow preview/calibration mode.
- **TCP frame split across packets & corrupted stream recovery**: `FrameSlicer` must reassemble frames split across arbitrary chunk boundaries, emit multiple coalesced frames from one chunk, and reset cleanly if `len > 65536`.
- **Opening 5s enemy overview timer vs early phase transition**: If a match moves into R1 prep before the 5s timer expires, or the user manually minimizes with `—`, the timer must cancel cleanly and never overwrite the active R1 prep view.
- **Screen rotation / tablet multi-window / cutout aspect ratio changes**: `BoardCalibrationStore` must key calibrations by aspect-ratio bucket (`w/h`) and `HomographyMapper` must clamp out-of-bounds projections without NaN/Infinity.
- **Rapid prep edits & combat transition sim cancellation**: `MobileEngineBridge` must debounce prep board edits (400ms) and immediately abort/ignore stale sim results once combat starts or a newer round arrives.

---

## File Structure

```text
arknights-live-android/
├── docs/superpowers/
│   ├── specs/2026-12-29-arknights-live-android-design.md
│   └── plans/2026-12-29-arknights-live-android.md
├── web-engine/                          # Vite + TS mobile engine & 30Hz sim bundle
│   ├── package.json
│   ├── tsconfig.json
│   ├── vite.config.ts
│   ├── src/
│   │   ├── buffer-polyfill.ts           # Minimal browser Buffer shim for src/engine
│   │   ├── engine-bridge.ts             # MobileEngineBridge (LiveEngine + route solver + sim coordinator)
│   │   ├── sim-worker.ts                # WebWorker running vendor/stronghold-sim
│   │   └── main.ts                      # Headless WebView entry point
│   └── test/
│       └── engine-bridge.test.mjs       # Node tests for frame ingestion, phase transitions, cancellation
├── app/
│   ├── build.gradle.kts
│   └── src/
│       ├── main/
│       │   ├── AndroidManifest.xml
│       │   ├── assets/engine/           # Built output from web-engine/ + trimmed data/
│       │   ├── res/                     # Layouts, drawables, strings, colors
│       │   └── java/com/arknightslive/android/
│       │       ├── MainActivity.kt
│       │       ├── model/
│       │       │   ├── OverlayModels.kt         # Data classes for EngineSnapshot, RoutePath, Prefs
│       │       │   └── AppPrefs.kt              # SharedPreferences wrapper (seeds, opacity, openingSec)
│       │       ├── capture/
│       │       │   ├── FrameSlicer.kt           # Big-endian u32 len + u32 msg + payload slicer
│       │       │   ├── Ipv4Packet.kt            # IPv4 / TCP / UDP header parser & builder
│       │       │   ├── TunForwarder.kt          # Protected socket TCP/UDP transparent relay + port mirror
│       │       │   └── LocalVpnService.kt       # Android VpnService (Official + Bilibili allowlist)
│       │       ├── engine/
│       │       │   └── EngineWebViewHost.kt     # Background headless WebView + JS bridge
│       │       └── overlay/
│       │           ├── PhaseVisibilityController.kt  # Strict phase & timer state machine
│       │           ├── HomographyMapper.kt           # 4-corner perspective transform (normalized -> px)
│       │           ├── BoardCalibrationStore.kt      # Per-aspect-ratio quad persistence
│       │           ├── PathOverlayWindow.kt          # Click-through Canvas routes + 4-corner calibration
│       │           ├── FunctionOverlayWindow.kt      # Translucent HUD + PC-style `—` minimize bar
│       │           ├── ControlBallWindow.kt          # iOS AssistiveTouch floating ball + quick menu
│       │           └── OverlayForegroundService.kt   # Coordinates VPN, EngineHost, and 3 windows
│       └── test/java/com/arknightslive/android/
│           ├── capture/FrameSlicerTest.kt
│           ├── capture/Ipv4PacketTest.kt
│           ├── overlay/PhaseVisibilityControllerTest.kt
│           └── overlay/HomographyMapperTest.kt
├── build.gradle.kts
├── settings.gradle.kts
└── gradle.properties
```

---

### Task 1: Toolchain Bootstrap & Android Project Scaffolding

**Files:**
- Create: `settings.gradle.kts`, `build.gradle.kts`, `gradle.properties`, `app/build.gradle.kts`, `app/src/main/AndroidManifest.xml`
- Create: `app/src/main/java/com/arknightslive/android/model/OverlayModels.kt`, `app/src/main/java/com/arknightslive/android/model/AppPrefs.kt`
- Test: `app/src/test/java/com/arknightslive/android/SanityTest.kt`

**Interfaces:**
- Produces: Gradle project `:app` (`com.arknightslive.android`), `EngineSnapshot`, `OverlayPhase`, `SimPredictData`, `BossPredictData`, `RoundStackItem`, `EnemyPreviewItem`, `RoutePolyline`, `AppPrefs`.

- [ ] **Step 1: Prepare portable JDK 17, Android SDK 34 cmdline-tools, and Node.js 22 in `~/.local/tools/` (if missing from host)**
  Verify `javac -version` (17), `$ANDROID_HOME/platforms/android-34`, `$ANDROID_HOME/build-tools/34.0.0`, and `node -v` (22.x).
- [ ] **Step 2: Initialize git repo at `/home/zhuza/.gemini/antigravity/scratch/arknights-live-android` and scaffold Gradle wrapper + Android module**
  Configure `minSdk = 26`, `targetSdk = 34`, `compileSdk = 34`, Kotlin + Coroutines + Material Components + JUnit 4/5. Declare permissions in `AndroidManifest.xml`: `INTERNET`, `SYSTEM_ALERT_WINDOW`, `FOREGROUND_SERVICE`, `FOREGROUND_SERVICE_SPECIAL_USE`, `POST_NOTIFICATIONS`, and `<queries>` for `com.hypergryph.arknights` & `com.hypergryph.arknights.bilibili`.
- [ ] **Step 3: Define shared data models in `OverlayModels.kt` and `AppPrefs.kt`**
  Include `OverlayPhase` (`IDLE`, `OPENING`, `NORMAL_PREP`, `NORMAL_COMBAT`, `BOSS_PREP`, `BOSS_COMBAT`), `EngineSnapshot`, `RoutePolyline`, `BoardQuad`, and `AppPrefs` (`simSeeds` default 12, `openingDurationSec` default 5, `panelOpacity` default 0.80f).
- [ ] **Step 4: Run Gradle unit test verification**
  Run: `./gradlew :app:testDebugUnitTest`
  Expected: `BUILD SUCCESSFUL`.
- [ ] **Step 5: Commit**
  `git commit -m "chore: scaffold Android project, models, and build config"`

---

### Task 2: Mobile Engine & 30Hz Simulation Web Bundle (`web-engine/`)

**Files:**
- Create: `web-engine/package.json`, `web-engine/tsconfig.json`, `web-engine/vite.config.ts`
- Create: `web-engine/src/buffer-polyfill.ts`, `web-engine/src/engine-bridge.ts`, `web-engine/src/sim-worker.ts`, `web-engine/src/main.ts`
- Test: `web-engine/test/engine-bridge.test.mjs`

**Interfaces:**
- Consumes: Cloned `arknights-live` v0.4.0 `src/engine/`, `ui/shared/board-projection.ts`, `ui/shared/routes-solver.ts`, `vendor/stronghold-sim/`, and latest `data/` JSON files.
- Produces: Built `app/src/main/assets/engine/index.html` + JS/Worker bundles exposing `window.mobileEngine.pushFrame(t, dir, msg, dataB64, port)`, `window.mobileEngine.forceSim()`, `window.mobileEngine.setSimSeeds(seeds)`, `window.mobileEngine.reset()`, and calling `window.AndroidBridge.onEngineUpdate(jsonStr)`.

- [ ] **Step 1: Write failing tests in `web-engine/test/engine-bridge.test.mjs`**
  Test:
  1. `MobileEngineBridge` decodes base64 frame payloads via `buffer-polyfill` without Node globals.
  2. Debounces rapid prep updates (400ms) into a single simulation dispatch.
  3. Cancels/discards in-flight prep simulation results when phase transitions to combat or round advances (Review Focus #5).
  4. Maps `ViewState` + `SimResult` into the compact `EngineSnapshot` JSON schema matching `OverlayModels.kt`.
- [ ] **Step 2: Run test to verify it fails**
  Run: `node --test web-engine/test/engine-bridge.test.mjs`
  Expected: FAIL (module not found).
- [ ] **Step 3: Implement `buffer-polyfill.ts`, `sim-worker.ts`, `engine-bridge.ts`, and `main.ts`**
  Load static `data/` JSONs via `fetch` (relative to `https://appassets.androidplatform.net/assets/engine/data/`), run `LiveEngine`, solve active wave routes via `routes-solver.ts`, and schedule 2-worker `Stronghold-Protocol` 30Hz sim runs with cancellation token per `(round, boardRevision)`.
- [ ] **Step 4: Build bundle into `app/src/main/assets/engine/` and run tests**
  Run: `npm --prefix web-engine run build && node --test web-engine/test/engine-bridge.test.mjs`
  Expected: All tests PASS and `app/src/main/assets/engine/index.html` exists.
- [ ] **Step 5: Commit**
  `git commit -m "feat: add mobile TS engine and 30Hz sim web bundle"`

---

### Task 3: Local `VpnService` Passive TCP Capture & Frame Slicer (`capture/`)

**Files:**
- Create: `app/src/main/java/com/arknightslive/android/capture/FrameSlicer.kt`
- Create: `app/src/main/java/com/arknightslive/android/capture/Ipv4Packet.kt`
- Create: `app/src/main/java/com/arknightslive/android/capture/TunForwarder.kt`
- Create: `app/src/main/java/com/arknightslive/android/capture/LocalVpnService.kt`
- Test: `app/src/test/java/com/arknightslive/android/capture/FrameSlicerTest.kt`
- Test: `app/src/test/java/com/arknightslive/android/capture/Ipv4PacketTest.kt`

**Interfaces:**
- Consumes: `OverlayModels` (port ranges `6000..6009`, `6100..6109`).
- Produces: `CapturedFrame(timestampMs: Long, dir: String, msg: Int, payload: ByteArray, port: Int)`, `FrameSlicer.feed(bytes: ByteArray, timestampMs: Long): List<CapturedFrame>`, `LocalVpnService` lifecycle intents (`ACTION_START`, `ACTION_STOP`) and `onFrame` callback flow.

- [ ] **Step 1: Write failing unit tests in `FrameSlicerTest.kt` and `Ipv4PacketTest.kt`**
  Cover (Review Focus #2):
  - Single complete frame (`u32BE len + u32BE msg + payload`).
  - Frame split across 3 chunks (header split + payload split).
  - 2 coalesced frames in 1 chunk.
  - Corrupted stream (`len > 65536`) resets buffer cleanly without OOM/crash.
  - IPv4 + TCP/UDP header parsing and checksum calculation round-trip.
- [ ] **Step 2: Run tests to verify failure**
  Run: `./gradlew :app:testDebugUnitTest --tests "*.capture.*"`
  Expected: FAIL (classes not found).
- [ ] **Step 3: Implement `FrameSlicer.kt`, `Ipv4Packet.kt`, `TunForwarder.kt`, and `LocalVpnService.kt`**
  - `LocalVpnService` iterates `listOf("com.hypergryph.arknights", "com.hypergryph.arknights.bilibili")`, calling `addAllowedApplication(pkg)` wrapped in `try/catch (NameNotFoundException)` (Review Focus #1: if neither installed, emit `NO_GAME_INSTALLED` status instead of crashing).
  - `TunForwarder` maintains non-blocking TCP/UDP NAT sessions over `VpnService.protect()` sockets, forwarding all traffic transparently and teeing ordered payloads for ports `6000..6009` and `6100..6109` into per-flow `FrameSlicer` instances.
- [ ] **Step 4: Run tests to verify pass**
  Run: `./gradlew :app:testDebugUnitTest --tests "*.capture.*"`
  Expected: PASS.
- [ ] **Step 5: Commit**
  `git commit -m "feat: add rootless VpnService passive TCP capture and frame slicer"`

---

### Task 4: Phase Visibility State Machine & Engine Host (`overlay/` + `engine/`)

**Files:**
- Create: `app/src/main/java/com/arknightslive/android/overlay/PhaseVisibilityController.kt`
- Create: `app/src/main/java/com/arknightslive/android/engine/EngineWebViewHost.kt`
- Create: `app/src/main/java/com/arknightslive/android/overlay/OverlayForegroundService.kt`
- Test: `app/src/test/java/com/arknightslive/android/overlay/PhaseVisibilityControllerTest.kt`

**Interfaces:**
- Consumes: `EngineSnapshot`, `CapturedFrame`, `AppPrefs`.
- Produces: `UiRenderState(showPanel: Boolean, panelCollapsed: Boolean, panelMode: PanelMode, openingRemainSec: Int, showPaths: Boolean, snapshot: EngineSnapshot?)`, `PhaseVisibilityController` state transitions, `OverlayForegroundService` binding `LocalVpnService` + `EngineWebViewHost`.

- [ ] **Step 1: Write failing unit tests in `PhaseVisibilityControllerTest.kt`**
  Cover all phase rules + Review Focus #3:
  - Opening enemy snapshot triggers `OPENING` panel for 5s countdown, then auto-hides.
  - Early transition from `OPENING` to `NORMAL_PREP` cancels 5s timer immediately.
  - Manual minimize (`—`) during `OPENING` or `NORMAL_PREP` collapses panel without timer overriding it.
  - `NORMAL_PREP` shows `SimPredict` + `RoundStacks` + paths (if path toggle ON).
  - `NORMAL_COMBAT` auto-collapses panel and hides paths.
  - `BOSS_PREP` (R14/R15) hides `RoundStacks` and shows ONLY `BOSS_PREDICT`.
  - `BOSS_COMBAT` shows slim `BOSS_DAMAGE_BAR` and hides paths.
  - `IDLE` hides panel and paths.
  - Control ball toggles (`togglePaths`, `togglePanel`, `reopenOpeningEnemies`) override cleanly.
- [ ] **Step 2: Run tests to verify failure**
  Run: `./gradlew :app:testDebugUnitTest --tests "*.PhaseVisibilityControllerTest"`
  Expected: FAIL.
- [ ] **Step 3: Implement `PhaseVisibilityController.kt`, `EngineWebViewHost.kt`, and `OverlayForegroundService.kt`**
  `EngineWebViewHost` uses `WebViewAssetLoader` (`https://appassets.androidplatform.net/assets/`) so ES modules and WebWorkers load cleanly offline inside Android WebView.
- [ ] **Step 4: Run tests to verify pass**
  Run: `./gradlew :app:testDebugUnitTest --tests "*.PhaseVisibilityControllerTest"`
  Expected: PASS.
- [ ] **Step 5: Commit**
  `git commit -m "feat: add phase visibility state machine and headless engine host"`

---

### Task 5: Full-Screen Click-Through Path Projection & 4-Corner Calibration

**Files:**
- Create: `app/src/main/java/com/arknightslive/android/overlay/HomographyMapper.kt`
- Create: `app/src/main/java/com/arknightslive/android/overlay/BoardCalibrationStore.kt`
- Create: `app/src/main/java/com/arknightslive/android/overlay/PathOverlayWindow.kt`
- Test: `app/src/test/java/com/arknightslive/android/overlay/HomographyMapperTest.kt`

**Interfaces:**
- Consumes: `RoutePolyline` (normalized `[0..1]` board coordinates), `BoardQuad` (4 screen corners).
- Produces: `HomographyMapper.project(u: Float, v: Float): PointF?`, `BoardCalibrationStore.load(width: Int, height: Int): BoardQuad`, `PathOverlayWindow` (`setRoutes`, `setVisible`, `setCalibrationMode`).

- [ ] **Step 1: Write failing unit tests in `HomographyMapperTest.kt`**
  Cover (Review Focus #4):
  - Unit square `(0,0),(1,0),(1,1),(0,1)` maps exactly to the 4 calibrated screen corners.
  - Center `(0.5, 0.5)` maps cleanly under trapezoidal perspective (matching Stronghold Protocol camera tilt).
  - Degenerate/collinear quad does not produce `NaN` or `Infinity` (falls back safely).
  - Aspect-ratio bucket key separates 16:9, 20:9, and 4:3 tablet ratios.
- [ ] **Step 2: Run tests to verify failure**
  Run: `./gradlew :app:testDebugUnitTest --tests "*.HomographyMapperTest"`
  Expected: FAIL.
- [ ] **Step 3: Implement `HomographyMapper.kt`, `BoardCalibrationStore.kt`, and `PathOverlayWindow.kt`**
  - Normal mode: `TYPE_APPLICATION_OVERLAY` with `FLAG_NOT_FOCUSABLE | FLAG_NOT_TOUCHABLE | FLAG_LAYOUT_IN_SCREEN | FLAG_LAYOUT_NO_LIMITS`, drawing smooth animated paths (amber for normal enemies, crimson/gold dashed for bounty/extra enemies) with direction chevrons.
  - Calibration mode: removes `FLAG_NOT_TOUCHABLE`, renders 5×9 perspective grid + 4 large touch-friendly corner drag targets + top pill (`完成校准` / `恢复默认`).
- [ ] **Step 4: Run tests to verify pass**
  Run: `./gradlew :app:testDebugUnitTest --tests "*.HomographyMapperTest"`
  Expected: PASS.
- [ ] **Step 5: Commit**
  `git commit -m "feat: add click-through path projection overlay and 4-corner calibration"`

---

### Task 6: Functional Floating Panel & AssistiveTouch Control Ball

**Files:**
- Create: `app/src/main/java/com/arknightslive/android/overlay/FunctionOverlayWindow.kt`
- Create: `app/src/main/java/com/arknightslive/android/overlay/ControlBallWindow.kt`
- Create: `app/src/main/res/layout/overlay_function_panel.xml`, `app/src/main/res/layout/overlay_control_ball.xml`, `app/src/main/res/drawable/bg_glass_panel.xml`, `app/src/main/res/drawable/bg_control_ball.xml`

**Interfaces:**
- Consumes: `UiRenderState` from `PhaseVisibilityController`, `AppPrefs`.
- Produces: Interactive translucent `FunctionOverlayWindow` (draggable header, PC-style `—` minimize button, phase-specific layouts) and independent `ControlBallWindow` (44dp floating ball, 3s idle dim to 40% + edge snap, tap-to-expand quick-action menu).

- [ ] **Step 1: Build XML layouts & glassmorphic drawables for both floating windows**
  Ensure responsive sizing across phone & tablet densities (`dp`/`sp` units) and clear visual contrast over Arknights' dark tactical UI.
- [ ] **Step 2: Implement `FunctionOverlayWindow.kt`**
  - Header bar: status dot + round label (`R7 休整` / `R14 Boss`) + PC-style `—` minimize button.
  - Dragging header moves panel smoothly and saves position.
  - Renders strictly the active `PanelMode`:
    - `OPENING`: enemy chips + 5s progress bar
    - `NORMAL_PREP`: leak probability / clear rate + operator death rates + compact round covenant stacks
    - `BOSS_PREP`: Boss total damage range, HP share %, 27w/30w cap alert badges (zero stacks shown)
    - `BOSS_COMBAT`: single-line live Boss damage bar
- [ ] **Step 3: Implement `ControlBallWindow.kt`**
  - Translucent circular floating ball (`44dp`), drags freely and snaps to nearest left/right screen edge on release, dims to `0.40f` after 3s idle.
  - Tap expands compact 2×3 quick-action menu (`路径 开/关`, `面板 开/关`, `棋盘校准`, `重算推演`, `透明度`, `退出监听`).
- [ ] **Step 4: Compile & run all unit tests**
  Run: `./gradlew :app:compileDebugKotlin :app:testDebugUnitTest`
  Expected: `BUILD SUCCESSFUL`.
- [ ] **Step 5: Commit**
  `git commit -m "feat: add translucent function panel and AssistiveTouch control ball"`

---

### Task 7: Minimal `MainActivity`, APK Build, and Samsung Tablet Live Verification

**Files:**
- Create: `app/src/main/java/com/arknightslive/android/MainActivity.kt`
- Create: `app/src/main/res/layout/activity_main.xml`

**Interfaces:**
- Consumes: `OverlayForegroundService`, `LocalVpnService`, `AppPrefs`, `BoardCalibrationStore`.
- Produces: Installable `app/build/outputs/apk/debug/app-debug.apk` (and copy to `dist/arknights-live-android-v0.4.0.apk`).

- [ ] **Step 1: Implement `MainActivity.kt` and `activity_main.xml`**
  - Detects installed CN Official (`com.hypergryph.arknights`) and Bilibili (`com.hypergryph.arknights.bilibili`) clients.
  - 3-item permission checklist (`悬浮窗权限`, `本地 VPN 授权`, `通知权限`) with one-tap request/settings intents.
  - Primary **启动实时助手 / 停止助手** button, **启动明日方舟** shortcut, and **预览悬浮窗（无需开局即可测试小白点/面板/校准）** button.
  - Lightweight settings: sim precision (`省电 8` / `均衡 12` / `精准 24`), opening enemy preview duration (`5s`), reset board calibration.
- [ ] **Step 2: Run full test suite & assemble APK**
  Run: `node --test web-engine/test/engine-bridge.test.mjs && ./gradlew :app:testDebugUnitTest :app:assembleDebug`
  Expected: All unit tests PASS and `app/build/outputs/apk/debug/app-debug.apk` generated.
- [ ] **Step 3: Verify APK on connected Samsung tablet via ADB**
  Run: `adb devices -l && adb install -r app/build/outputs/apk/debug/app-debug.apk && adb shell am start -n com.arknightslive.android/.MainActivity`
  Verify no crash in `adb logcat -d -s AndroidRuntime:E` and take a screenshot via `adb exec-out screencap -p` to visually verify layout on the Samsung tablet.
- [ ] **Step 4: Commit**
  `git commit -m "feat: add MainActivity launcher and verify APK on Samsung tablet"`
