# Arknights Live Android 移植架构与后续更新思路

> 基于 `c-x-b/arknights-live` **v0.4.0**（GPL-3.0-or-later）移植的免 Root Android（手机 / 平板）实时悬浮助手。
> 本文档面向原仓库作者与维护者，完整说明安卓端的技术路线、零改动复用上游引擎的方法、实机踩坑与修复方案，以及后续游戏版本更新时的同步流程。

---

## 1. 核心设计思路：为什么这样架构？

移动端和桌面端最大的差异在于：**安卓免 Root 无法用 Npcap/ETW 抓包，也不能跑 Electron，但安卓自带 `VpnService`、`WindowManager` 系统悬浮窗与 Chromium WebView（支持 ES Modules + WebWorkers）。**

因此我们采用了 **「Kotlin 原生壳（抓包 + 多悬浮窗）+ 100% 复用原版 TS 引擎与 30Hz 推演内核」** 的混合架构：

```text
  《明日方舟》官服 / B 服（仅按包名接管，不影响其他 App）
         │  Android 本地 VpnService (TUN)
         ▼
  Kotlin TunForwarder（protect() 透明直连转发，零改包、不装证书、不劫持 HTTPS）
         │  旁路复制 TCP 6000-6009（房间服）/ 6100-6109（战斗服）
         ▼
  FrameSlicer（严格对齐 src/live/flows.ts：u32BE len <= 65536 + u32BE msg + payload）
         │  JavascriptInterface (Base64)
         ▼
  1×1 透明悬浮 WebView（离线 WebViewAssetLoader，防 Android 14-16 冻结渲染进程）
    ├── LiveEngine（直接 Vite 打包原版 src/engine/，零修改源码）
    ├── routes-solver（直接打包 ui/shared/routes-solver.ts + 20 份地图 terrainCells）
    └── 3×WebWorker 并行池（直接打包 vendor/stronghold-sim + sim-spec-builder + sim-boss）
         │  精简 JSON EngineSnapshot
         ▼
  Kotlin 原生多悬浮窗（TYPE_APPLICATION_OVERLAY）
    ├── PathOverlayWindow（全屏 100% 点击穿透路径投影 + 4 角单应透视校准）
    ├── FunctionOverlayWindow（半透明战术卡片 + PC 风格 `—` 横杠缩小）
    ├── WaveBannerWindow（顶部居中：本波 + 下波出怪预告，覆盖休整与决策选卡回合）
    ├── MatchEnemiesWindow（开局自动弹 5s 的全回合出怪 + ✈空军总览浮屏）
    └── ControlBallWindow（独立 iOS 小白点操作端，一键开关路径/面板/出怪/校准/重算）
```

**移动端主动裁剪（减轻内存与体积，最终 APK 仅 ~15 MB）**：
- 砍掉 Studio 历史回放台、`.jsonl` 落盘记录、录屏（`ak-win`）与森空岛模块；
- 仅打包最新版静态表（`data/*.json`）、最新版推演数据（`vendor/stronghold-sim/data/versions/act3autochess-v3_1_1/*.json`）和 20 份纯 JSON 地形障碍表（`assets/maps/tunlab/maps/*-{initial,boss}.json`，不打 `.webp` 底图）。

---

## 2. 零改动复用上游代码的做法（`web-engine/`）

原版 `src/engine/`、`ui/shared/routes-solver.ts`、`vendor/stronghold-sim/` 与 `scripts/sim-spec-builder.mjs`、`scripts/sim-boss.mjs` 本身几乎全是纯 JS/TS，仅有极少数 Node API 依赖（读 JSON 文件的 `node:fs` / `node:path` / `node:url`，`Buffer`，以及 `sim-boss.mjs` 里的 `node:timers/promises`）。

通过 Vite alias 注入 5 个极小垫片（总计不足 150 行），即可**完全不改上游源码**直接打成浏览器 ES Module + WebWorker 包：
1. **`buffer-polyfill.ts`**：必须在模块**顶层作为副作用**给 `globalThis.Buffer` 赋值，并放在 `main.ts` 第一条 `import`（否则 ES Module import 提升会导致 `engine.ts` 顶层 `Buffer.from('aceffect_enemy_', 'ascii')` 报 `Buffer is not defined`）。
2. **`vfs-shim.ts` + `vfs-path-shim.ts`**：启动时通过 `fetch('./data/*.json')` 预加载静态表写入内存虚拟文件系统，随后直接调用 `loadChessData('/')`（注意根目录传 `'/'` 而不是 `'/data'`）与 `new LiveEngine(chessData, 4, false)`。
3. **`vfs-url-shim.ts` + `vfs-timers-shim.ts`**：分别垫片 `fileURLToPath`/`pathToFileURL` 和 `setImmediate`。
4. **3×WebWorker 并行 30Hz 推演池**：
   - 将默认 10 遍种子（设置可选 6 / 10 / 20 遍）平均分摊给 3 个 WebWorker 并行跑 `createBattleFromSpec` + `HeadlessJob`；
   - **关键点 1**：`ctx.spVersion` 必须使用 `shared/versions.js` 里的正式版本 ID（如 `'act3autochess@V3_1_1'`，而不是目录名 `act3autochess-v3_1_1`）；
   - **关键点 2**：结算结果在 `out.result.perPlayer[playerId]` 下（`counted = (pp.leaked || []).filter(l => l && l.counted !== false)`），并复用 `sim-worker-host.mjs` 的 `missedKill` 判定「悬赏稳收」概率，通过 `battle.on('enemyLeak' / 'unitDeath')` 输出极简分路与阵亡诊断（如「下路被突破 · 玛恩纳阵亡」）；
   - **关键点 3**：对 `(round, board, bonds, waveActions, extraEnemies, bounties)` 做指纹去重，避免战斗服每 3 秒一次的心跳包（`msg=2`）打断或重跑推演。
5. **地形障碍寻路**：
   - 预加载 `m01–m12` 的 `*-initial.json` 和 `*-boss.json` 中的 `cells`，按 `state.mapId` 传给 `solveRoutesForEnemy(routeData, state, target, cells)`（注意返回值为 `SolvedEnemyRoute[]` 数组）；
   - 归一化棋盘坐标取格子中心：`u = (col - 2 + 0.5) / 9`，`v = (5 - row + 0.5) / 4`。

---

## 3. 安卓实机踩坑总结（极其重要）

在三星 Galaxy Tab S9（Android 16）与其他手机实测中，先后定位并解决了以下 6 个核心平台坑：

1. **Android 14–16 后台冻结独立 WebView**：
   - 仅用 `WebView(applicationContext)` 不挂载窗口时，系统 `ActivityManager` 会在 10 秒后冻结 `sandboxed_process0` 导致 JS 引擎停摆。
   - **解法**：将 WebView 挂载为 `1×1 px`、`alpha = 0f`、`FLAG_NOT_TOUCHABLE | FLAG_NOT_FOCUSABLE` 的 `TYPE_APPLICATION_OVERLAY` 透明窗口并调用 `onResume()`/`resumeTimers()`，彻底防止冻结。
2. **多机型 HTTPS 认证/热更卡死（自研用户态 TUN TCP 转发器的 5 个必备项）**：
   - Android `VpnService` 只能按 App 分流（`addAllowedApplication` 同时加入 `com.hypergryph.arknights` 与 `com.hypergryph.arknights.bilibili`，缺失时 catch 跳过），无法仅按端口分流，因此游戏登录的 HTTPS 443 也会经过转发器。
   - 必须具备：
     1. **每条连接单线程有序上行写队列 + `TcpStreamAssembler` 乱序重组**（切忌直接丢线程池并发写 `Socket`，会打乱 TLS 分片）；
     2. **正确处理 TCP 半关闭（`FIN` 调用 `socket.shutdownOutput()` 而非直接 `close()`）**；
     3. **下行 `TcpSendWindow` 滑动窗口 + 3 次重复 ACK 快重传 + 600ms RTO 超时重传**（否则大体积热更/配置回包会冲爆非三星机型的 TUN 队列并永久卡死）；
     4. **`SYN-ACK` 携带 `MSS = 1360` 选项，且对重复 `SYN` 保留正在建连的会话**（防止 4G/5G 慢网下重复 SYN 杀掉建连死循环）；
     5. **动态读取系统当前活跃 IPv4 DNS**（`ConnectivityManager.getLinkProperties`），并丢弃 UDP 443（QUIC/HTTP3）让客户端平滑回退到稳态 TCP HTTPS。
3. **极速模式与多回合悬赏**：
   - Boss 回合不能写死 `14/15`，应按 `round > (state.enemyPool?.normalMax ?? 13)` 判断（极速单人 `normalMax = 8`，Boss 在 R9）；
   - 持续 2 回合/多回合的悬赏（`bounty.until >= round + 1`）需要同时注入到「下波预告」和次轮路径/悬赏推演中。
4. **多屏幕比例棋盘投影校准**：
   - 按长宽比分桶（`4_3` / `16_10` / `16_9` / `20_9`）分别持久化 4 角透视单应矩阵（`HomographyMapper`），平板与手机互不干扰。

---

## 4. 后续游戏更新时作者如何一键同步

当《明日方舟》卫戍协议更新新赛季 / 新热更版本（如 `V3_1_2` 或后续版本）时，只需在原仓库同步完数据后执行以下 4 步即可产出新版 APK：

1. **同步静态表与地图地形**：
   - 拷贝原仓库最新 `data/*.json` → `app/src/main/assets/engine/data/`
   - 拷贝原仓库新增地图 `assets/maps/tunlab/maps/*-{initial,boss}.json` → `app/src/main/assets/engine/maps/` 并更新 `manifest.json`
2. **同步 30Hz 推演内核数据**：
   - 拷贝最新 `vendor/stronghold-sim/data/versions/<新版本目录>/*.json` → `app/src/main/assets/engine/sim-data/`
   - 更新 `web-engine/src/real-sim-worker.ts` 中的 `spVersion` 为新版本 ID（如 `'act3autochess@V3_1_2'`）
3. **重新编译前端引擎与 Worker 包**：
   ```bash
   cd web-engine && npm run build
   ```
4. **重新编译安卓 APK**：
   ```bash
   ./gradlew :app:testDebugUnitTest :app:assembleRelease   # 或 assembleDebug
   ```

> **后续可选优化方向（供作者参考）**：
> - 将 `vendor/stronghold-sim/server/sim/content/kits/ops/*.js` 用 Vite `import.meta.glob('./ops/*.js', { eager: true })` 静态注册，可在移动端补全所有干员的自定义特化脚本；
> - 若未来希望进一步提升跨机型大流量下载稳定性，也可将用户态 TCP 转发层替换为成熟的 C/Rust `lwIP` / `smoltcp` JNI 静态库，保留上层 `FrameSlicer` 与多悬浮窗不变。
