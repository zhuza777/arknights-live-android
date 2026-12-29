package com.arknightslive.android.overlay

import android.content.Context
import android.graphics.Color
import android.graphics.PixelFormat
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.view.Gravity
import android.view.LayoutInflater
import android.view.View
import android.view.WindowManager
import android.widget.LinearLayout
import android.widget.TextView
import com.arknightslive.android.R
import com.arknightslive.android.model.WavePlanRound

/**
 * Floating popup showing the full-match round-by-round enemy plan (explicitly highlighting
 * flying/air-unit rounds with ✈ and Boss rounds). Auto-displays for 5 seconds at match start,
 * then disappears; can be reopened anytime via the "出怪显示" button in the AssistiveTouch ball.
 */
class MatchEnemiesWindow(
    private val context: Context,
    private val windowManager: WindowManager
) {
    private val rootView: View = LayoutInflater.from(context).inflate(R.layout.overlay_match_enemies, null)
    private val tvCountdown: TextView = rootView.findViewById(R.id.tvMatchEnemiesCountdown)
    private val btnClose: TextView = rootView.findViewById(R.id.btnCloseMatchEnemies)
    private val container: LinearLayout = rootView.findViewById(R.id.wavePlanContainer)

    private val handler = Handler(Looper.getMainLooper())
    private var attached = false
    private var visible = false
    private var remainSec = 0
    private var lastPlan: List<WavePlanRound> = emptyList()
    private var currentRound: Int = 0
    private var autoShownPlanKey: String = ""

    private val countdownTick = object : Runnable {
        override fun run() {
            if (!visible) return
            remainSec -= 1
            if (remainSec <= 0) {
                hide()
            } else {
                tvCountdown.text = "${remainSec}s 后自动关闭"
                handler.postDelayed(this, 1000L)
            }
        }
    }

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
        gravity = Gravity.CENTER
    }

    init {
        btnClose.setOnClickListener { hide() }
    }

    fun attach() {
        if (attached) return
        rootView.visibility = View.GONE
        windowManager.addView(rootView, layoutParams)
        attached = true
    }

    fun detach() {
        handler.removeCallbacks(countdownTick)
        if (!attached) return
        runCatching { windowManager.removeView(rootView) }
        attached = false
    }

    fun updatePlan(plan: List<WavePlanRound>, curRound: Int, autoDurationSec: Int = 5) {
        currentRound = curRound
        if (plan.isEmpty()) return
        lastPlan = plan
        val planKey = plan.joinToString("|") { "${it.round}:${it.enemies.firstOrNull()?.id}" }

        if (visible) {
            renderRows()
        }

        // Auto-popup for 5 seconds once when a brand new match's wave plan first arrives
        if (planKey != autoShownPlanKey) {
            autoShownPlanKey = planKey
            show(autoCloseSec = autoDurationSec)
        }
    }

    fun resetMatch() {
        autoShownPlanKey = ""
        lastPlan = emptyList()
        hide()
    }

    fun toggleManual(): Boolean {
        return if (visible) {
            hide()
            false
        } else {
            show(autoCloseSec = 0)
            true
        }
    }

    fun show(autoCloseSec: Int = 0) {
        if (!attached) return
        handler.removeCallbacks(countdownTick)
        renderRows()
        visible = true
        rootView.visibility = View.VISIBLE
        if (autoCloseSec > 0) {
            remainSec = autoCloseSec
            tvCountdown.visibility = View.VISIBLE
            tvCountdown.text = "${remainSec}s 后自动关闭"
            handler.postDelayed(countdownTick, 1000L)
        } else {
            tvCountdown.visibility = View.GONE
        }
    }

    fun hide() {
        handler.removeCallbacks(countdownTick)
        visible = false
        if (attached) rootView.visibility = View.GONE
    }

    private fun renderRows() {
        container.removeAllViews()
        if (lastPlan.isEmpty()) {
            val tv = TextView(context).apply {
                text = "暂未收到本局出怪表（进入卫戍协议开局后自动同步）"
                setTextColor(Color.parseColor("#94A3B8"))
                textSize = 12f
                setPadding(4, 10, 4, 10)
            }
            container.addView(tv)
            return
        }

        for (w in lastPlan) {
            val row = TextView(context).apply {
                val curMark = if (w.round == currentRound) "▶ " else "   "
                val airBadge = if (w.hasAir) " [✈飞机]" else ""
                val bossBadge = if (w.isBoss) " [Boss]" else ""
                val enemiesText = w.enemies.joinToString(" · ") { e ->
                    val prefix = if (e.isAir) "✈" else ""
                    if (e.count > 1) "$prefix${e.name}×${e.count}" else "$prefix${e.name}"
                }
                text = "${curMark}R${w.round}${airBadge}${bossBadge}：$enemiesText"
                textSize = 12f
                setPadding(6, 5, 6, 5)
                setTextColor(
                    when {
                        w.isBoss -> Color.parseColor("#FB7185")
                        w.hasAir -> Color.parseColor("#FBBF24")
                        w.round == currentRound -> Color.parseColor("#38BDF8")
                        else -> Color.parseColor("#E2E8F0")
                    }
                )
            }
            container.addView(row)
        }
    }
}
