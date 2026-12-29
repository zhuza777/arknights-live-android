package com.arknightslive.android.overlay

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.Service
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.view.WindowManager
import androidx.core.app.NotificationCompat
import com.arknightslive.android.capture.CapturedFrame
import com.arknightslive.android.capture.LocalVpnService
import com.arknightslive.android.engine.EngineWebViewHost
import com.arknightslive.android.model.AppPrefs
import com.arknightslive.android.model.BossPredictData
import com.arknightslive.android.model.EnemyPreviewItem
import com.arknightslive.android.model.EngineSnapshot
import com.arknightslive.android.model.OverlayPhase
import com.arknightslive.android.model.RoundStackItem
import com.arknightslive.android.model.RoutePoint
import com.arknightslive.android.model.RoutePolyline
import com.arknightslive.android.model.SimDeathStat
import com.arknightslive.android.model.SimPredictData
import com.arknightslive.android.model.WavePlanRound

/**
 * Foreground service coordinating the three floating overlay windows, the phase state machine,
 * the headless v0.4.0 LiveEngine WebView, and frames streamed from LocalVpnService.
 */
class OverlayForegroundService : Service() {

    private lateinit var prefs: AppPrefs
    private lateinit var calibrationStore: BoardCalibrationStore
    private lateinit var phaseController: PhaseVisibilityController
    private lateinit var pathWindow: PathOverlayWindow
    private lateinit var functionWindow: FunctionOverlayWindow
    private lateinit var waveBanner: WaveBannerWindow
    private lateinit var matchEnemiesWindow: MatchEnemiesWindow
    private lateinit var controlBall: ControlBallWindow
    private lateinit var engineHost: EngineWebViewHost

    private val handler = Handler(Looper.getMainLooper())
    private var lastRenderState: UiRenderState? = null
    private var tickScheduled = false
    private val tickRunnable = object : Runnable {
        override fun run() {
            tickScheduled = false
            val state = phaseController.onTick(System.currentTimeMillis())
            applyRenderState(state)
            if (state.snapshot?.phase == OverlayPhase.OPENING && state.openingRemainSec > 0) {
                tickScheduled = true
                handler.postDelayed(this, 1000L)
            }
        }
    }

    private val frameListener: (CapturedFrame) -> Unit = { frame ->
        engineHost.pushFrame(frame)
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        prefs = AppPrefs(this)
        calibrationStore = BoardCalibrationStore(this)
        phaseController = PhaseVisibilityController(prefs.openingDurationSec).apply {
            setPathsEnabled(prefs.pathsEnabled)
        }

        val wm = getSystemService(WINDOW_SERVICE) as WindowManager

        pathWindow = PathOverlayWindow(this, wm, calibrationStore) {
            controlBall.refreshLabels(
                phaseController.isPathsEnabled(),
                phaseController.isPanelEnabled(),
                false,
                prefs.panelOpacity
            )
        }

        functionWindow = FunctionOverlayWindow(this, wm, prefs) { collapsed ->
            applyRenderState(phaseController.setMinimized(collapsed))
        }

        waveBanner = WaveBannerWindow(this, wm, prefs)
        matchEnemiesWindow = MatchEnemiesWindow(this, wm)

        controlBall = ControlBallWindow(
            context = this,
            windowManager = wm,
            prefs = prefs,
            onTogglePaths = {
                val next = !phaseController.isPathsEnabled()
                prefs.pathsEnabled = next
                applyRenderState(phaseController.setPathsEnabled(next))
                next
            },
            onTogglePanel = {
                val next = !phaseController.isPanelEnabled()
                var renderState = phaseController.setPanelEnabled(next)
                if (next && !renderState.showPanel) {
                    val vpnMsg = if (LocalVpnService.isRunning) {
                        "本地抓包 VPN 已开启 · 等待进入卫戍协议对局"
                    } else {
                        "本地抓包 VPN 未开启 · 请回助手主界面点「开启实时助手」"
                    }
                    renderState = phaseController.onSnapshot(
                        EngineSnapshot(
                            phase = OverlayPhase.OPENING,
                            round = 0,
                            statusLabel = if (LocalVpnService.isRunning) "监听中" else "未开启抓包",
                            banPoolNames = listOf(vpnMsg)
                        ),
                        System.currentTimeMillis()
                    )
                }
                applyRenderState(renderState)
                next
            },
            onToggleCalibration = {
                val next = !pathWindow.isCalibrating()
                pathWindow.setCalibrationMode(next)
                next
            },
            onToggleMatchEnemies = {
                matchEnemiesWindow.toggleManual()
            },
            onRerunSim = { engineHost.forceSim() },
            onCycleOpacity = {
                val steps = listOf(0.95f, 0.82f, 0.68f, 0.52f)
                val cur = prefs.panelOpacity
                val next = steps.firstOrNull { it < cur - 0.05f } ?: steps.first()
                prefs.panelOpacity = next
                functionWindow.setOpacity(next)
                waveBanner.setOpacity(next)
                next
            },
            onStopAll = {
                stopService(Intent(this, LocalVpnService::class.java).setAction(LocalVpnService.ACTION_STOP))
                stopSelf()
            }
        )

        engineHost = EngineWebViewHost(
            context = this,
            windowManager = wm,
            onSnapshot = { snap ->
                applyRenderState(phaseController.onSnapshot(snap, System.currentTimeMillis()))
            },
            onReady = {
                engineHost.setSimSeeds(prefs.simSeeds)
            }
        )
        engineHost.start(this)

        pathWindow.attach()
        functionWindow.attach()
        waveBanner.attach()
        matchEnemiesWindow.attach()
        controlBall.attach()
        LocalVpnService.frameListeners.add(frameListener)
        isRunning = true
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        startForegroundCompat()
        when (intent?.action) {
            ACTION_START -> {
                matchEnemiesWindow.resetMatch()
                applyRenderState(
                    phaseController.onSnapshot(
                        EngineSnapshot(OverlayPhase.IDLE, 0, "等待对局"),
                        System.currentTimeMillis()
                    )
                )
            }
            ACTION_STOP -> {
                stopSelf()
                return START_NOT_STICKY
            }
            ACTION_PREVIEW_DEMO -> {
                val demoMode = intent.getStringExtra(EXTRA_DEMO_PHASE) ?: "NORMAL_PREP"
                applyRenderState(phaseController.onSnapshot(buildDemoSnapshot(demoMode), System.currentTimeMillis()))
            }
            ACTION_UPDATE_PREFS -> {
                phaseController.setOpeningDurationSec(prefs.openingDurationSec)
                engineHost.setSimSeeds(prefs.simSeeds)
                functionWindow.setOpacity(prefs.panelOpacity)
                waveBanner.setOpacity(prefs.panelOpacity)
            }
        }
        return START_STICKY
    }

    private fun applyRenderState(state: UiRenderState) {
        if (state == lastRenderState) return
        lastRenderState = state

        functionWindow.render(state)
        waveBanner.render(state, phaseController.isPanelEnabled())
        pathWindow.setRoutes(state.snapshot?.routes ?: emptyList(), state.showPaths)

        val snap = state.snapshot
        if (snap != null && snap.matchWavePlan.isNotEmpty()) {
            matchEnemiesWindow.updatePlan(snap.matchWavePlan, snap.round, prefs.openingDurationSec)
        }

        // Only run 1s timer during OPENING countdown; zero periodic wakeups otherwise
        if (snap?.phase == OverlayPhase.OPENING && state.openingRemainSec > 0 && !tickScheduled) {
            tickScheduled = true
            handler.postDelayed(tickRunnable, 1000L)
        }
    }

    private fun startForegroundCompat() {
        val mgr = getSystemService(NotificationManager::class.java)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val ch = NotificationChannel(
                CHANNEL_ID,
                "卫戍协议悬浮层",
                NotificationManager.IMPORTANCE_LOW
            )
            mgr.createNotificationChannel(ch)
        }
        val notif: Notification = NotificationCompat.Builder(this, CHANNEL_ID)
            .setContentTitle("卫戍悬浮小组件运行中")
            .setContentText("轻点屏幕小白点可开关路径投影、悬浮面板与棋盘校准")
            .setSmallIcon(android.R.drawable.ic_menu_compass)
            .setOngoing(true)
            .build()

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            startForeground(NOTIF_ID, notif, ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE)
        } else {
            startForeground(NOTIF_ID, notif)
        }
    }

    private fun buildDemoSnapshot(mode: String): EngineSnapshot {
        val demoRoutes = listOf(
            RoutePolyline(
                enemyId = "demo_walk",
                enemyName = "重装防御者",
                isBounty = false,
                points = listOf(
                    RoutePoint(0.95f, 0.25f),
                    RoutePoint(0.65f, 0.25f),
                    RoutePoint(0.65f, 0.72f),
                    RoutePoint(0.05f, 0.72f)
                )
            ),
            RoutePolyline(
                enemyId = "demo_bounty",
                enemyName = "悬赏目标",
                isBounty = true,
                points = listOf(
                    RoutePoint(0.95f, 0.80f),
                    RoutePoint(0.35f, 0.80f),
                    RoutePoint(0.35f, 0.28f),
                    RoutePoint(0.05f, 0.28f)
                )
            )
        )
        return when (mode) {
            "OPENING" -> EngineSnapshot(
                phase = OverlayPhase.OPENING,
                round = 0,
                statusLabel = "开局敌情",
                openingEnemies = listOf(
                    EnemyPreviewItem("e1", "重装防御者", 6),
                    EnemyPreviewItem("e2", "帝国炮火先兆者", 2),
                    EnemyPreviewItem("e3", "蒸汽骑士", 1, isBoss = true)
                )
            )
            "BOSS_PREP" -> EngineSnapshot(
                phase = OverlayPhase.BOSS_PREP,
                round = 14,
                statusLabel = "R14 Boss 休整",
                bossPredict = BossPredictData(
                    status = "ready",
                    round = 14,
                    minDamage = 1_380_000L,
                    maxDamage = 1_690_000L,
                    meanDamage = 1_520_000L,
                    hpSharePct = 50.7,
                    rank = 1,
                    capWarn27w = 2,
                    capWarn30w = 1
                ),
                routes = demoRoutes
            )
            else -> EngineSnapshot(
                phase = OverlayPhase.NORMAL_PREP,
                round = 7,
                statusLabel = "R7 休整 (预览)",
                waveEnemies = listOf(
                    EnemyPreviewItem("e1", "源石虫", 6),
                    EnemyPreviewItem("e2", "重装防御者", 2),
                    EnemyPreviewItem("e3", "悬赏目标", 1, isBounty = true)
                ),
                nextWaveRound = 8,
                nextWaveTypeName = "远程狙击",
                nextWaveEnemies = listOf(
                    EnemyPreviewItem("e4", "弩手组长", 4),
                    EnemyPreviewItem("e5", "帝国炮火先兆者", 2)
                ),
                matchWavePlan = listOf(
                    WavePlanRound(1, "近战", false, false, listOf(EnemyPreviewItem("e1", "源石虫", 6))),
                    WavePlanRound(2, "空军", true, false, listOf(EnemyPreviewItem("e2", "妖怪MKII", 4, isAir = true), EnemyPreviewItem("e3", "重装防御者", 2))),
                    WavePlanRound(7, "混编", false, false, listOf(EnemyPreviewItem("e1", "源石虫", 6), EnemyPreviewItem("e3", "重装防御者", 2))),
                    WavePlanRound(8, "空军", true, false, listOf(EnemyPreviewItem("e4", "帝国无人机", 5, isAir = true), EnemyPreviewItem("e5", "炮火先兆者", 2))),
                    WavePlanRound(9, "Boss", false, true, listOf(EnemyPreviewItem("e6", "蒸汽骑士", 1, isBoss = true)))
                ),
                simPredict = SimPredictData(
                    status = "ready",
                    round = 7,
                    seeds = prefs.simSeeds,
                    clearProb = 0.88,
                    leakProb = 0.12,
                    meanLeaks = 0.18,
                    topDeaths = listOf(
                        SimDeathStat("玛恩纳", 0.25, elite = true),
                        SimDeathStat("伊内丝", 0.08, elite = false)
                    ),
                    summary = "防线基本稳固"
                ),
                roundStacks = listOf(
                    RoundStackItem("b1", "精准", 3, 18),
                    RoundStackItem("b2", "灵巧", 2, 12)
                ),
                routes = demoRoutes
            )
        }
    }

    override fun onDestroy() {
        isRunning = false
        handler.removeCallbacks(tickRunnable)
        LocalVpnService.frameListeners.remove(frameListener)
        controlBall.detach()
        matchEnemiesWindow.detach()
        waveBanner.detach()
        functionWindow.detach()
        pathWindow.detach()
        engineHost.destroy()
        super.onDestroy()
    }

    companion object {
        const val ACTION_START = "com.arknightslive.android.OVERLAY_START"
        const val ACTION_STOP = "com.arknightslive.android.OVERLAY_STOP"
        const val ACTION_PREVIEW_DEMO = "com.arknightslive.android.OVERLAY_PREVIEW"
        const val ACTION_UPDATE_PREFS = "com.arknightslive.android.OVERLAY_UPDATE_PREFS"
        const val EXTRA_DEMO_PHASE = "demo_phase"

        private const val CHANNEL_ID = "arknights_live_overlay"
        private const val NOTIF_ID = 1002

        @Volatile var isRunning: Boolean = false
            private set
    }
}
