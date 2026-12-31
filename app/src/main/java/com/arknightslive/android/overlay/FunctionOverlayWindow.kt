package com.arknightslive.android.overlay

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.PixelFormat
import android.os.Build
import android.view.Gravity
import android.view.LayoutInflater
import android.view.MotionEvent
import android.view.View
import android.view.WindowManager
import android.widget.LinearLayout
import android.widget.TextView
import com.arknightslive.android.R
import com.arknightslive.android.model.AppPrefs
import com.arknightslive.android.model.PanelMode
import java.util.Locale
import kotlin.math.roundToInt

/**
 * Translucent floating functional HUD panel with draggable header bar and PC-style `—` minimize button.
 * Renders strictly what is relevant for the active round phase.
 */
class FunctionOverlayWindow(
    context: Context,
    private val windowManager: WindowManager,
    private val prefs: AppPrefs,
    private val onMinimizeToggle: (Boolean) -> Unit
) {
    private val rootView: View = LayoutInflater.from(context).inflate(R.layout.overlay_function_panel, null)
    private val headerView: View = rootView.findViewById(R.id.panelHeader)
    private val tvHeaderTitle: TextView = rootView.findViewById(R.id.tvHeaderTitle)
    private val btnMinimize: TextView = rootView.findViewById(R.id.btnMinimize)
    private val panelBody: LinearLayout = rootView.findViewById(R.id.panelBody)

    private val sectionOpening: LinearLayout = rootView.findViewById(R.id.sectionOpening)
    private val tvOpeningCountdown: TextView = rootView.findViewById(R.id.tvOpeningCountdown)
    private val tvOpeningEnemies: TextView = rootView.findViewById(R.id.tvOpeningEnemies)

    private val sectionNormalPrep: LinearLayout = rootView.findViewById(R.id.sectionNormalPrep)
    private val tvSimRisk: TextView = rootView.findViewById(R.id.tvSimRisk)
    private val tvBountyStatus: TextView = rootView.findViewById(R.id.tvBountyStatus)
    private val tvDiagnosis: TextView = rootView.findViewById(R.id.tvDiagnosis)
    private val tvSimDeaths: TextView = rootView.findViewById(R.id.tvSimDeaths)
    private val tvRoundStacks: TextView = rootView.findViewById(R.id.tvRoundStacks)

    private val sectionBossPrep: LinearLayout = rootView.findViewById(R.id.sectionBossPrep)
    private val tvBossDamageMain: TextView = rootView.findViewById(R.id.tvBossDamageMain)
    private val tvBossDamageSub: TextView = rootView.findViewById(R.id.tvBossDamageSub)
    private val tvBossCapWarn: TextView = rootView.findViewById(R.id.tvBossCapWarn)

    private val sectionBossCombat: LinearLayout = rootView.findViewById(R.id.sectionBossCombat)
    private val tvBossLiveBar: TextView = rootView.findViewById(R.id.tvBossLiveBar)
    private val btnBossDetailToggle: TextView = rootView.findViewById(R.id.btnBossDetailToggle)
    private val bossSeatBarContainer: LinearLayout = rootView.findViewById(R.id.bossSeatBarContainer)
    private val bossCombatDetails: LinearLayout = rootView.findViewById(R.id.bossCombatDetails)
    private val tvBossPlayersDps: TextView = rootView.findViewById(R.id.tvBossPlayersDps)
    private val bossOpsDivider: View = rootView.findViewById(R.id.bossOpsDivider)
    private val tvBossOpsHeader: TextView = rootView.findViewById(R.id.tvBossOpsHeader)
    private val tvBossOpsDps: TextView = rootView.findViewById(R.id.tvBossOpsDps)

    private var attached = false
    private var collapsed = false
    private var bossDetailsExpanded = true

    private val layoutParams = WindowManager.LayoutParams(
        WindowManager.LayoutParams.WRAP_CONTENT,
        WindowManager.LayoutParams.WRAP_CONTENT,
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O)
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY
        else
            @Suppress("DEPRECATION") WindowManager.LayoutParams.TYPE_PHONE,
        WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
            WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
        PixelFormat.TRANSLUCENT
    ).apply {
        gravity = Gravity.TOP or Gravity.START
        x = prefs.panelX
        y = prefs.panelY
    }

    init {
        rootView.alpha = prefs.panelOpacity
        btnMinimize.setOnClickListener {
            onMinimizeToggle(!collapsed)
        }
        btnBossDetailToggle.setOnClickListener {
            bossDetailsExpanded = !bossDetailsExpanded
            btnBossDetailToggle.text = if (bossDetailsExpanded) "精简" else "详情"
            bossCombatDetails.visibility = if (bossDetailsExpanded) View.VISIBLE else View.GONE
        }
        setupHeaderDrag()
    }

    @SuppressLint("ClickableViewAccessibility")
    private fun setupHeaderDrag() {
        var initX = 0
        var initY = 0
        var downX = 0f
        var downY = 0f
        headerView.setOnTouchListener { _, event ->
            when (event.action) {
                MotionEvent.ACTION_DOWN -> {
                    initX = layoutParams.x
                    initY = layoutParams.y
                    downX = event.rawX
                    downY = event.rawY
                    true
                }
                MotionEvent.ACTION_MOVE -> {
                    layoutParams.x = (initX + (event.rawX - downX)).roundToInt()
                    layoutParams.y = (initY + (event.rawY - downY)).roundToInt()
                    if (attached) windowManager.updateViewLayout(rootView, layoutParams)
                    true
                }
                MotionEvent.ACTION_UP -> {
                    prefs.panelX = layoutParams.x
                    prefs.panelY = layoutParams.y
                    true
                }
                else -> false
            }
        }
    }

    fun attach() {
        if (attached) return
        rootView.visibility = View.GONE
        windowManager.addView(rootView, layoutParams)
        attached = true
    }

    fun detach() {
        if (!attached) return
        runCatching { windowManager.removeView(rootView) }
        attached = false
    }

    fun setOpacity(alpha: Float) {
        rootView.alpha = alpha.coerceIn(0.35f, 1.0f)
    }

    fun render(state: UiRenderState) {
        if (!attached) return
        collapsed = state.panelCollapsed
        if (!state.showPanel || state.snapshot == null) {
            rootView.visibility = View.GONE
            return
        }

        rootView.visibility = View.VISIBLE
        val snap = state.snapshot
        tvHeaderTitle.text = snap.statusLabel
        btnMinimize.text = if (collapsed) "+" else "—"
        panelBody.visibility = if (collapsed) View.GONE else View.VISIBLE
        if (collapsed) return

        sectionOpening.visibility = View.GONE
        sectionNormalPrep.visibility = View.GONE
        sectionBossPrep.visibility = View.GONE
        sectionBossCombat.visibility = View.GONE

        when (state.panelMode) {
            PanelMode.OPENING -> {
                sectionOpening.visibility = View.VISIBLE
                tvOpeningCountdown.text = "本局敌情概览 · ${state.openingRemainSec}s 后自动收起"
                val enemiesText = if (snap.openingEnemies.isNotEmpty()) {
                    snap.openingEnemies.joinToString("  ·  ") { e ->
                        if (e.isBoss) "【Boss】${e.name}" else "${e.name}×${e.count}"
                    }
                } else {
                    snap.banPoolNames.firstOrNull() ?: "等待本局出怪数据…"
                }
                tvOpeningEnemies.text = enemiesText
            }
            PanelMode.NORMAL_PREP -> {
                sectionNormalPrep.visibility = View.VISIBLE
                val sim = snap.simPredict
                if (sim == null || sim.status == "idle") {
                    tvSimRisk.text = "等待布阵推演…"
                    tvSimRisk.setTextColor(0xFF38BDF8.toInt())
                    tvBountyStatus.visibility = View.GONE
                    tvDiagnosis.visibility = View.GONE
                    tvSimDeaths.text = "部署干员后自动计算漏怪风险与阵亡率"
                } else if (sim.status == "running") {
                    tvSimRisk.text = "正在推演 (${sim.seeds} 遍)…"
                    tvSimRisk.setTextColor(0xFF38BDF8.toInt())
                    tvBountyStatus.visibility = View.GONE
                    tvDiagnosis.visibility = View.GONE
                    tvSimDeaths.text = ""
                } else {
                    val leakPct = (sim.leakProb * 100.0).roundToInt()
                    val clearPct = (sim.clearProb * 100.0).roundToInt()
                    if (leakPct == 0) {
                        tvSimRisk.text = "0 漏 · 通关 100% (${sim.seeds}遍)"
                        tvSimRisk.setTextColor(0xFF22C55E.toInt())
                    } else {
                        val leakStr = String.format(Locale.US, "%.1f", sim.meanLeaks)
                        tvSimRisk.text = "均漏 ${leakStr} 只 · 风险 ${leakPct}% (通关 ${clearPct}%)"
                        tvSimRisk.setTextColor(
                            if (leakPct <= 30) 0xFFFBBF24.toInt() else 0xFFFB7185.toInt()
                        )
                    }
                    if (sim.bountyText.isNotEmpty()) {
                        tvBountyStatus.visibility = View.VISIBLE
                        tvBountyStatus.text = sim.bountyText
                        tvBountyStatus.setTextColor(
                            if (sim.bountySecure) 0xFF22C55E.toInt() else 0xFFFBBF24.toInt()
                        )
                    } else {
                        tvBountyStatus.visibility = View.GONE
                    }
                    if (sim.diagnosis.isNotEmpty()) {
                        tvDiagnosis.visibility = View.VISIBLE
                        tvDiagnosis.text = sim.diagnosis
                    } else {
                        tvDiagnosis.visibility = View.GONE
                    }
                    tvSimDeaths.text = if (sim.topDeaths.isEmpty()) {
                        "关键阵亡率：稳定（${sim.summary.ifEmpty { "无高危干员" }}）"
                    } else {
                        "阵亡率：" + sim.topDeaths.take(3).joinToString(" / ") {
                            "${it.name} ${(it.deadRate * 100).roundToInt()}%"
                        }
                    }
                }
                tvRoundStacks.text = if (snap.roundStacks.isEmpty()) {
                    "本回合暂无新增叠层"
                } else {
                    snap.roundStacks.joinToString("  ") { "${it.name} +${it.delta} (${it.total})" }
                }
            }
            PanelMode.BOSS_PREP -> {
                sectionBossPrep.visibility = View.VISIBLE
                val boss = snap.bossPredict
                if (boss == null || boss.status == "idle") {
                    tvBossDamageMain.text = "等待 Boss 总伤推演…"
                    tvBossDamageSub.text = ""
                    tvBossCapWarn.visibility = View.GONE
                } else if (boss.status == "running") {
                    tvBossDamageMain.text = boss.progressText.ifEmpty { "正在推演 Boss 总伤…" }
                    tvBossDamageSub.text = ""
                    tvBossCapWarn.visibility = View.GONE
                } else {
                    tvBossDamageMain.text = "预计总伤 ${formatDamage(boss.minDamage)} ~ ${formatDamage(boss.maxDamage)}"
                    val rankPart = boss.rank?.let { " · 预计第 $it 名" } ?: ""
                    tvBossDamageSub.text = String.format(
                        Locale.US,
                        "均值 %s · 血池占比 %.1f%%%s",
                        formatDamage(boss.meanDamage),
                        boss.hpSharePct,
                        rankPart
                    )
                    if (boss.capWarn30w > 0 || boss.capWarn27w > 0) {
                        tvBossCapWarn.visibility = View.VISIBLE
                        tvBossCapWarn.text = "限伤预警：30w红警×${boss.capWarn30w}  27w黄警×${boss.capWarn27w}"
                    } else {
                        tvBossCapWarn.visibility = View.GONE
                    }
                }
            }
            PanelMode.BOSS_COMBAT -> {
                sectionBossCombat.visibility = View.VISIBLE
                val bar = snap.bossDamageBar
                if (bar != null) {
                    val rankStr = bar.rank?.let { " · #$it" } ?: ""
                    val secStr = if (bar.dpsSeconds > 0.5) " (${bar.dpsSeconds.roundToInt()}s)" else ""
                    tvBossLiveBar.text = String.format(
                        Locale.US,
                        "我方 %s (%.1f%%)%s%s",
                        formatDamage(bar.currentDamage),
                        bar.hpSharePct,
                        rankStr,
                        secStr
                    )

                    // Proportional team color bar (Amber=Self, Cyan/Emerald/Violet=Teammates)
                    bossSeatBarContainer.removeAllViews()
                    val teammateColors = intArrayOf(0xFF38BDF8.toInt(), 0xFF34D399.toInt(), 0xFFA78BFA.toInt())
                    var mateIdx = 0
                    for (p in bar.players) {
                        val weight = p.teamPct.toFloat().coerceAtLeast(0.5f)
                        val color = if (p.isSelf) 0xFFF59E0B.toInt() else teammateColors[mateIdx++ % teammateColors.size]
                        val seg = View(rootView.context).apply {
                            setBackgroundColor(color)
                            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.MATCH_PARENT, weight)
                        }
                        bossSeatBarContainer.addView(seg)
                    }

                    btnBossDetailToggle.text = if (bossDetailsExpanded) "精简" else "详情"
                    bossCombatDetails.visibility = if (bossDetailsExpanded) View.VISIBLE else View.GONE

                    if (bar.players.isNotEmpty()) {
                        tvBossPlayersDps.visibility = View.VISIBLE
                        tvBossPlayersDps.text = bar.players.mapIndexed { idx, p ->
                            val tag = if (p.isSelf) "★我(${p.seat}P)" else "${p.seat}P ${p.nick.take(4)}"
                            val dpsPart = if (p.dps > 0L) " · ${formatDps(p.dps)}" else ""
                            String.format(
                                Locale.US,
                                "#%d %s  %s (%.1f%%%s)",
                                idx + 1,
                                tag,
                                formatDamage(p.damage),
                                p.teamPct,
                                dpsPart
                            )
                        }.joinToString("\n")
                    } else {
                        tvBossPlayersDps.visibility = View.GONE
                    }

                    if (bar.operators.isNotEmpty()) {
                        bossOpsDivider.visibility = View.VISIBLE
                        tvBossOpsHeader.visibility = View.VISIBLE
                        tvBossOpsDps.visibility = View.VISIBLE
                        tvBossOpsDps.text = bar.operators.take(5).joinToString("\n") { op ->
                            val dpsPart = if (op.dps > 0L) " · ${formatDps(op.dps)}" else ""
                            val seatTag = if (op.isSelf) "" else "[${op.seat}P] "
                            String.format(
                                Locale.US,
                                "%s%s  %s (%.1f%%%s)",
                                seatTag,
                                op.name,
                                formatDamage(op.damage),
                                op.seatPct,
                                dpsPart
                            )
                        }
                    } else {
                        bossOpsDivider.visibility = View.GONE
                        tvBossOpsHeader.visibility = View.GONE
                        tvBossOpsDps.visibility = View.GONE
                    }
                } else {
                    tvBossLiveBar.text = "Boss 战斗中…"
                    bossSeatBarContainer.removeAllViews()
                    bossCombatDetails.visibility = View.GONE
                }
            }
            PanelMode.HIDDEN -> {
                rootView.visibility = View.GONE
            }
        }
    }

    companion object {
        fun formatDamage(dmg: Long): String {
            return when {
                dmg >= 1_000_000L -> String.format(Locale.US, "%.0fW", dmg / 10_000.0)
                dmg >= 10_000L -> String.format(Locale.US, "%.1fW", dmg / 10_000.0)
                else -> dmg.toString()
            }
        }

        fun formatDps(dps: Long): String {
            return when {
                dps >= 10_000L -> String.format(Locale.US, "%.1fW/s", dps / 10_000.0)
                dps >= 1_000L -> String.format(Locale.US, "%.1fk/s", dps / 1_000.0)
                else -> "${dps}/s"
            }
        }
    }
}
