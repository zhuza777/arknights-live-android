package com.arknightslive.android.overlay

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.PixelFormat
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.view.Gravity
import android.view.LayoutInflater
import android.view.MotionEvent
import android.view.View
import android.view.WindowManager
import android.widget.LinearLayout
import android.widget.TextView
import com.arknightslive.android.R
import com.arknightslive.android.model.AppPrefs
import kotlin.math.abs
import kotlin.math.roundToInt

/**
 * Independent iOS AssistiveTouch-style floating control ball ("操作端").
 * Draggable anywhere, snaps to nearest screen edge on release, dims to 40% after 3s idle,
 * and opens a quick-action menu to toggle paths, panel, board calibration, sim rerun, opacity, or stop.
 */
class ControlBallWindow(
    private val context: Context,
    private val windowManager: WindowManager,
    private val prefs: AppPrefs,
    private val onTogglePaths: () -> Boolean,
    private val onTogglePanel: () -> Boolean,
    private val onToggleCalibration: () -> Boolean,
    private val onToggleMatchEnemies: () -> Unit,
    private val onRerunSim: () -> Unit,
    private val onCycleOpacity: () -> Float,
    private val onStopAll: () -> Unit
) {
    private val rootView: View = LayoutInflater.from(context).inflate(R.layout.overlay_control_ball, null)
    private val ballHandle: View = rootView.findViewById(R.id.ballHandle)
    private val quickMenu: LinearLayout = rootView.findViewById(R.id.quickMenu)
    private val btnTogglePath: TextView = rootView.findViewById(R.id.btnTogglePath)
    private val btnTogglePanel: TextView = rootView.findViewById(R.id.btnTogglePanel)
    private val btnCalibrate: TextView = rootView.findViewById(R.id.btnCalibrate)
    private val btnMatchEnemies: TextView = rootView.findViewById(R.id.btnMatchEnemies)
    private val btnRerunSim: TextView = rootView.findViewById(R.id.btnRerunSim)
    private val btnOpacity: TextView = rootView.findViewById(R.id.btnOpacity)
    private val btnStopAll: TextView = rootView.findViewById(R.id.btnStopAll)

    private val handler = Handler(Looper.getMainLooper())
    private val dimRunnable = Runnable {
        if (!menuOpen) ballHandle.alpha = 0.40f
    }

    private var attached = false
    private var menuOpen = false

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
        val screenW = context.resources.displayMetrics.widthPixels
        x = if (prefs.ballX >= 0) prefs.ballX else (screenW - 140).coerceAtLeast(24)
        y = prefs.ballY
    }

    init {
        refreshLabels(prefs.pathsEnabled, true, false, prefs.panelOpacity)
        setupBallTouch()
        setupMenuClicks()
    }

    @SuppressLint("ClickableViewAccessibility")
    private fun setupBallTouch() {
        var initX = 0
        var initY = 0
        var downX = 0f
        var downY = 0f
        var dragged = false

        ballHandle.setOnTouchListener { _, event ->
            when (event.action) {
                MotionEvent.ACTION_DOWN -> {
                    wakeBall()
                    initX = layoutParams.x
                    initY = layoutParams.y
                    downX = event.rawX
                    downY = event.rawY
                    dragged = false
                    true
                }
                MotionEvent.ACTION_MOVE -> {
                    val dx = event.rawX - downX
                    val dy = event.rawY - downY
                    if (abs(dx) > 10f || abs(dy) > 10f) dragged = true
                    if (dragged) {
                        layoutParams.x = (initX + dx).roundToInt()
                        layoutParams.y = (initY + dy).roundToInt()
                        if (attached) windowManager.updateViewLayout(rootView, layoutParams)
                    }
                    true
                }
                MotionEvent.ACTION_UP -> {
                    if (!dragged) {
                        toggleMenu()
                    } else {
                        snapToEdge()
                    }
                    scheduleDim()
                    true
                }
                else -> false
            }
        }
    }

    private fun setupMenuClicks() {
        btnTogglePath.setOnClickListener {
            val enabled = onTogglePaths()
            btnTogglePath.text = if (enabled) "路径: 开" else "路径: 关"
            btnTogglePath.setTextColor(if (enabled) 0xFF38BDF8.toInt() else 0xFF94A3B8.toInt())
            closeMenu()
        }
        btnTogglePanel.setOnClickListener {
            val enabled = onTogglePanel()
            btnTogglePanel.text = if (enabled) "面板: 开" else "面板: 关"
            btnTogglePanel.setTextColor(if (enabled) 0xFF38BDF8.toInt() else 0xFF94A3B8.toInt())
            closeMenu()
        }
        btnCalibrate.setOnClickListener {
            val cal = onToggleCalibration()
            btnCalibrate.text = if (cal) "退出校准" else "棋盘校准"
            closeMenu()
        }
        btnMatchEnemies.setOnClickListener {
            onToggleMatchEnemies()
            closeMenu()
        }
        btnRerunSim.setOnClickListener {
            onRerunSim()
            closeMenu()
        }
        btnOpacity.setOnClickListener {
            val nextAlpha = onCycleOpacity()
            btnOpacity.text = "透明度 ${(nextAlpha * 100).roundToInt()}%"
        }
        btnStopAll.setOnClickListener {
            closeMenu()
            onStopAll()
        }
    }

    fun refreshLabels(pathsOn: Boolean, panelOn: Boolean, calibrating: Boolean, opacity: Float) {
        btnTogglePath.text = if (pathsOn) "路径: 开" else "路径: 关"
        btnTogglePath.setTextColor(if (pathsOn) 0xFF38BDF8.toInt() else 0xFF94A3B8.toInt())
        btnTogglePanel.text = if (panelOn) "面板: 开" else "面板: 关"
        btnTogglePanel.setTextColor(if (panelOn) 0xFF38BDF8.toInt() else 0xFF94A3B8.toInt())
        btnCalibrate.text = if (calibrating) "退出校准" else "棋盘校准"
        btnOpacity.text = "透明度 ${(opacity * 100).roundToInt()}%"
    }

    private fun toggleMenu() {
        menuOpen = !menuOpen
        quickMenu.visibility = if (menuOpen) View.VISIBLE else View.GONE
        wakeBall()
        if (!menuOpen) scheduleDim()
    }

    private fun closeMenu() {
        menuOpen = false
        quickMenu.visibility = View.GONE
        scheduleDim()
    }

    private fun snapToEdge() {
        val screenW = context.resources.displayMetrics.widthPixels
        val margin = 16
        val ballW = ballHandle.width.coerceAtLeast(110)
        layoutParams.x = if (layoutParams.x + ballW / 2 < screenW / 2) margin else (screenW - ballW - margin).coerceAtLeast(margin)
        prefs.ballX = layoutParams.x
        prefs.ballY = layoutParams.y
        if (attached) windowManager.updateViewLayout(rootView, layoutParams)
    }

    private fun wakeBall() {
        handler.removeCallbacks(dimRunnable)
        ballHandle.alpha = 0.92f
    }

    private fun scheduleDim() {
        handler.removeCallbacks(dimRunnable)
        handler.postDelayed(dimRunnable, 3000L)
    }

    fun attach() {
        if (attached) return
        windowManager.addView(rootView, layoutParams)
        attached = true
        scheduleDim()
    }

    fun detach() {
        handler.removeCallbacks(dimRunnable)
        if (!attached) return
        runCatching { windowManager.removeView(rootView) }
        attached = false
    }
}
