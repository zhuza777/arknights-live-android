<div align="center">

# Arknights Live Android（卫戍实时助手）

**《明日方舟》「卫戍协议」Android 手机 / 平板端免 Root 实时悬浮助手**

[![Platform](https://img.shields.io/badge/platform-Android%208.0%2B-3DDC84?style=flat-square)](#快速上手)
[![Clients](https://img.shields.io/badge/clients-官服%20%26%20B服-38BDF8?style=flat-square)](#核心特性)
[![License: GPL-3.0](https://img.shields.io/badge/license-GPL--3.0--or--later-blue?style=flat-square)](./LICENSE)
[![Upstream](https://img.shields.io/badge/upstream-c--x--b%2Farknights--live%20v0.4.0-orange?style=flat-square)](https://github.com/c-x-b/arknights-live)

</div>

> **安全与非商业同人声明**
> - 本项目基于 [c-x-b/arknights-live](https://github.com/c-x-b/arknights-live)（v0.4.0）与 [Stronghold-Protocol](https://github.com/sganggs/Stronghold-Protocol) 移植，遵循 **GPL-3.0-or-later** 开源协议，为免费、非商业玩家自制同人工具，与上海鹰角网络科技有限公司（Hypergryph）无关联。
> - **纯只读本地旁路**：通过 Android 系统自带本地 `VpnService` 仅按包名接管《明日方舟》（官服 / B 服）流量并原封不动透明转发，**不修改游戏本体、不注入进程、不读/改游戏内存、不安装根证书、不拦截解密 HTTPS、不执行任何自动点击或挂机操作**，所有解析与 30Hz 战斗推演均在设备本地离线完成，不上传任何数据。
> - 静态游戏数据与角色/敌人名称著作权归上海鹰角网络科技有限公司所有，详见 [ASSETS.md](./ASSETS.md)。

---

## 核心特性

1. **免 Root 双服支持**：自动识别并同时支持国服官服（`com.hypergryph.arknights`）与 B 服（`com.hypergryph.arknights.bilibili`），不影响手机上其他 App 网络。
2. **完整复用原版 30Hz 战斗推演内核**：
   - 3 线程 WebWorker 并行跑 **10 遍真实 30Hz 战斗模拟**（设置可选 6 / 10 / 20 遍）；
   - 精准展示 **漏怪数量、通关率、关键干员阵亡率、悬赏稳收概率** 与 **极简漏怪原因诊断**（如「下路被突破 · 干员阵亡」「防空不足」）；
   - **Boss 回合（极速 R9 / 常规 R14–15）** 自动隐藏干扰项，仅聚焦 Boss 总伤预测区间、血池占比与 27w/30w 单击限伤预警。
3. **绕障碍物全屏棋盘路径投影**：
   - 常态 **100% 点击穿透**，绝不遮挡游戏触控；
   - 内置全部 20 份地图地形障碍表（`m01–m12`），地面怪严格绕开高台与冰块/箱子，区分悬赏/额外怪虚线；
   - 支持 **4 角透视拖拽校准**，按屏幕比例（`16:10` / `16:9` / `20:9` / `4:3`）独立记忆，手机和平板无缝共用。
4. **专为触屏设计的轻量化悬浮交互**：
   - **功能端悬浮面板**：半透明深色卡片 + PC 风格 **`—` 横杠**一键缩小/展开，按回合阶段自动显隐，进战自动收敛；
   - **顶部出怪预告条**：贴在「回合 | 休息一下 | 血量」下方，同时显示 **本波 + 下波出怪**（含跨回合持续悬赏怪），并在选悬赏/装备的决策回合保持可见；
   - **开局 5 秒全回合出怪浮屏**：开局自动弹出 5 秒列出全回合怪物并高亮 **`[✈飞机]`** 空军与 **`[Boss]`** 回合，随后自动消失；
   - **独立 iOS 小白点操作端**：闲置 3 秒自动贴边半透明，点击展开快捷菜单（路径开关、面板开关、出怪显示、棋盘校准、重算推演、透明度、退出助手）。
5. **移动端极致轻量化**：主动砍掉 PC 端历史回放台（Studio）、`.jsonl` 落盘录像与录屏功能，完整 APK 仅 **~15 MB**。

---

## 快速上手

1. 前往本仓库 **Releases** 页面下载最新 **Release 正式签名版** `arknights-live-android-*-release.apk` 安装（若之前装过早期 debug 测试版，首次切换正式版需先卸载旧版，此后所有正式版均可直接覆盖更新）；
2. 打开「卫戍实时助手」，依次开启 **悬浮窗权限**、**通知权限** 与 **后台保活（关闭电池优化）**；
3. 点击蓝色按钮 **「开启实时助手（本地抓包 + 悬浮窗）」**，同意一次系统本地 VPN 提示；
4. 点击 **「启动明日方舟」** 进入卫戍协议即可使用：
   - 首次进休整期后，可点屏幕上的**小白点 →「棋盘校准」**，把四个角拖到对齐游戏棋盘四角后点「完成校准」；
   - 不打卫戍协议时，点小白点 → **「退出助手」** 即可关闭本地 VPN。

> **⚠️ 重要注意事项（必看）**：
> - **防止杀后台导致游戏断线**：本助手运行期间通过本地 `VpnService` 转发《明日方舟》的网络流量，**如果手机系统在后台强杀掉本助手进程，当前游戏连接会立即中断**。强烈建议在主界面点击「3. 后台保活（关闭电池优化）」，并在手机多任务界面**将本助手上锁**（部分国产系统如小米/荣耀/OPPO/vivo 还建议开启「允许自启动 / 后台无限制」）。
> - **VPN 互斥**：由于 Android 系统限制同时只能开启一个 VPN，开启本助手期间请勿同时开启其他加速器或 VPN。
> - 已在 **荣耀手机、vivo 手机、三星 Galaxy Tab S9（Android 16）** 实测通过；若在其他机型遇到问题，欢迎带机型、系统版本与复现步骤提交 Issue。

---

## 从源码构建

### 环境要求
- JDK 17、Android SDK 34（`platforms;android-34`、`build-tools;34.0.0`）
- Node.js 22+

### 构建步骤

```bash
# 1. 准备上游主仓库源码（用于 Vite 打包 src/engine 与 vendor/stronghold-sim）
git clone --depth 1 --branch v0.4.0 https://github.com/c-x-b/arknights-live.git upstream/arknights-live

# 2. 构建前端引擎与 30Hz 推演 Worker 包
cd web-engine
npm ci
npm run build
cd ..

# 3. 运行测试并打包 Android APK
./gradlew :app:testDebugUnitTest :app:assembleDebug
```

编译产物位于 `app/build/outputs/apk/debug/app-debug.apk`。完整架构与后续同步上游版本的步骤请参见 [docs/ANDROID_PORT_ARCHITECTURE.md](./docs/ANDROID_PORT_ARCHITECTURE.md)。

---

## 致谢与开源协议

- 衷心感谢 **[c-x-b/arknights-live](https://github.com/c-x-b/arknights-live)** 提供核心协议解析状态机、路线求解器与整体战术设计；
- 衷心感谢 **[sganggs/Stronghold-Protocol](https://github.com/sganggs/Stronghold-Protocol)** 提供 30Hz 卫戍协议战斗推演内核；
- 感谢 **Kengxxiao/ArknightsGameData** 与 **Tunlab** 提供的静态数据与地形网格参考。

本项目源代码按 **[GNU General Public License v3.0 or later](./LICENSE)** 协议开源。
