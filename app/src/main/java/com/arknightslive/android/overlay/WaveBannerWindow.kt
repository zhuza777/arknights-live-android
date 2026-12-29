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
import android.widget.TextView
import com.arknightslive.android.R
import com.arknightslive.android.model.AppPrefs
import com.arknightslive.android.model.EnemyPreviewItem
import com.arknightslive.android.model.OverlayPhase
import kotlin.math.roundToInt

/**
 * Compact top-center wave preview strip anchored right under the game's
 * "回合 X | 休息一下 | HP" bar. Shows current wave + next wave enemies during
 * opening, prep, and reward/bounty decision screens; auto-hides in combat.
 */
class WaveBannerWindow(
    context: Context,
    private val windowManager: WindowManager,
    private val prefs: AppPrefs
) {
    private val rootView: View = LayoutInflater.from(context).inflate(R.layout.overlay_wave_banner, null)
    private val headerView: View = rootView.findViewById(R.id.waveBannerHeader)
    private val tvCurWave: TextView = rootView.findViewById(R.id.tvCurWave)
    private val tvNextWave: TextView = rootView.findViewById(R.id.tvNextWave)
    private val btnMinimize: TextView = rootView.findViewById(R.id.btnWaveMinimize)

    private var attached = false
    private var collapsed = false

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
        gravity = Gravity.TOP or Gravity.CENTER_HORIZONTAL
        x = 0
        y = (context.resources.displayMetrics.heightPixels * 0.068f).roundToInt()
    }

    init {
        rootView.alpha = prefs.panelOpacity
        btnMinimize.setOnClickListener {
            collapsed = !collapsed
            btnMinimize.text = if (collapsed) "+" else "—"
            tvNextWave.visibility = if (collapsed) View.GONE else View.VISIBLE
        }
        setupDrag()
    }

    @SuppressLint("ClickableViewAccessibility")
    private fun setupDrag() {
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

    fun render(state: UiRenderState, panelEnabled: Boolean) {
        if (!attached) return
        val snap = state.snapshot
        if (!panelEnabled || snap == null) {
            rootView.visibility = View.GONE
            return
        }

        val showInPhase = snap.inDecision ||
            snap.phase == OverlayPhase.OPENING ||
            snap.phase == OverlayPhase.NORMAL_PREP ||
            snap.phase == OverlayPhase.BOSS_PREP

        val hasAnyEnemy = snap.waveEnemies.isNotEmpty() || snap.nextWaveEnemies.isNotEmpty()
        if (!showInPhase || !hasAnyEnemy) {
            rootView.visibility = View.GONE
            return
        }

        rootView.visibility = View.VISIBLE
        val curPrefix = if (snap.round > 0) "本波 R${snap.round}: " else "本波: "
        tvCurWave.text = if (snap.waveEnemies.isNotEmpty()) {
            curPrefix + formatEnemySummary(snap.waveEnemies)
        } else {
            "${curPrefix}等待同步"
        }

        val nextLabel = buildString {
            append("下波")
            if (snap.nextWaveRound > 0) append(" R${snap.nextWaveRound}")
            if (snap.nextWaveTypeName.isNotEmpty()) append("(${snap.nextWaveTypeName})")
            append(": ")
            if (snap.nextWaveEnemies.isNotEmpty()) {
                append(formatEnemySummary(snap.nextWaveEnemies))
            } else {
                append("暂未同步下波计划")
            }
        }
        tvNextWave.text = nextLabel
        tvNextWave.visibility = if (collapsed) View.GONE else View.VISIBLE
    }

    private fun formatEnemySummary(list: List<EnemyPreviewItem>): String {
        return list.take(5).joinToString(" · ") { e ->
            val tag = when {
                e.isBoss -> "[Boss]"
                e.isBounty -> "[赏]"
                else -> ""
            }
            if (e.count > 1) "$tag${e.name}×${e.count}" else "$tag${e.name}"
        }
    }
}
