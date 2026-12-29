package com.arknightslive.android.overlay

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.DashPathEffect
import android.graphics.Paint
import android.graphics.Path
import android.graphics.PixelFormat
import android.graphics.RectF
import android.os.Build
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.WindowManager
import com.arknightslive.android.model.BoardQuad
import com.arknightslive.android.model.RoutePolyline
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.sin

/**
 * Full-screen transparent overlay that projects enemy routes onto the Stronghold Protocol board.
 * Outside calibration mode, FLAG_NOT_TOUCHABLE guarantees 100% click-through to the game.
 */
class PathOverlayWindow(
    private val context: Context,
    private val windowManager: WindowManager,
    private val calibrationStore: BoardCalibrationStore,
    private val onCalibrationDone: () -> Unit
) {
    private var attached = false
    private var visible = false
    private var calibrating = false
    private var routes: List<RoutePolyline> = emptyList()
    private var quad: BoardQuad = BoardCalibrationStore.defaultQuadForBucket("16_10")

    private val overlayView = PathCanvasView(context)
    private val layoutParams = WindowManager.LayoutParams(
        WindowManager.LayoutParams.MATCH_PARENT,
        WindowManager.LayoutParams.MATCH_PARENT,
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O)
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY
        else
            @Suppress("DEPRECATION") WindowManager.LayoutParams.TYPE_PHONE,
        NORMAL_FLAGS,
        PixelFormat.TRANSLUCENT
    ).apply {
        gravity = Gravity.TOP or Gravity.START
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            layoutInDisplayCutoutMode =
                WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES
        }
    }

    fun attach() {
        if (attached) return
        val metrics = context.resources.displayMetrics
        quad = calibrationStore.load(metrics.widthPixels, metrics.heightPixels)
        windowManager.addView(overlayView, layoutParams)
        attached = true
        updateVisibility()
    }

    fun detach() {
        if (!attached) return
        runCatching { windowManager.removeView(overlayView) }
        attached = false
    }

    fun setRoutes(newRoutes: List<RoutePolyline>, shouldShow: Boolean) {
        if (newRoutes == routes && shouldShow == visible) return
        routes = newRoutes
        visible = shouldShow
        updateVisibility()
        if (calibrating || (visible && routes.isNotEmpty())) {
            overlayView.invalidate()
        }
    }

    fun setCalibrationMode(enabled: Boolean) {
        calibrating = enabled
        layoutParams.flags = if (enabled) CALIB_FLAGS else NORMAL_FLAGS
        if (attached) {
            val metrics = context.resources.displayMetrics
            if (enabled) {
                quad = calibrationStore.load(metrics.widthPixels, metrics.heightPixels)
            } else {
                calibrationStore.save(metrics.widthPixels, metrics.heightPixels, quad)
            }
            windowManager.updateViewLayout(overlayView, layoutParams)
            updateVisibility()
            overlayView.invalidate()
        }
    }

    fun isCalibrating(): Boolean = calibrating

    private fun updateVisibility() {
        overlayView.visibility = if (calibrating || (visible && routes.isNotEmpty())) View.VISIBLE else View.GONE
    }

    private inner class PathCanvasView(ctx: Context) : View(ctx) {
        private val normalRoutePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.argb(215, 251, 191, 36) // Amber
            style = Paint.Style.STROKE
            strokeWidth = 7f
            strokeCap = Paint.Cap.ROUND
            strokeJoin = Paint.Join.ROUND
        }
        private val bountyRoutePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.argb(230, 244, 63, 94) // Rose/Crimson for bounty/extra enemies
            style = Paint.Style.STROKE
            strokeWidth = 8f
            strokeCap = Paint.Cap.ROUND
            strokeJoin = Paint.Join.ROUND
            pathEffect = DashPathEffect(floatArrayOf(22f, 12f), 0f)
        }
        private val arrowPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.WHITE
            style = Paint.Style.FILL
        }
        private val gridPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.argb(180, 56, 189, 248)
            style = Paint.Style.STROKE
            strokeWidth = 3f
        }
        private val handlePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.argb(230, 56, 189, 248)
            style = Paint.Style.FILL
        }
        private val handleStroke = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.WHITE
            style = Paint.Style.STROKE
            strokeWidth = 4f
        }
        private val pillBgPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.argb(220, 15, 23, 42)
            style = Paint.Style.FILL
        }
        private val textPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.WHITE
            textSize = 36f
            textAlign = Paint.Align.CENTER
        }

        private var activeCorner = -1
        private val doneBtnRect = RectF()
        private val resetBtnRect = RectF()

        override fun onDraw(canvas: Canvas) {
            super.onDraw(canvas)
            val w = width.toFloat()
            val h = height.toFloat()
            if (w <= 0f || h <= 0f) return

            val mapper = HomographyMapper(quad)

            if (calibrating) {
                drawCalibrationGrid(canvas, mapper, w, h)
                drawCalibrationControls(canvas, w)
            }

            if (routes.isNotEmpty() && (visible || calibrating)) {
                for (route in routes) {
                    val paint = if (route.isBounty) bountyRoutePaint else normalRoutePaint
                    val path = Path()
                    val screenPts = route.points.map { pt ->
                        val (nx, ny) = mapper.projectNormalized(pt.u, pt.v)
                        nx * w to ny * h
                    }
                    screenPts.forEachIndexed { idx, (x, y) ->
                        if (idx == 0) path.moveTo(x, y) else path.lineTo(x, y)
                    }
                    canvas.drawPath(path, paint)

                    // Draw directional chevron at segment midpoint
                    if (screenPts.size >= 2) {
                        val mid = screenPts.size / 2
                        val (x1, y1) = screenPts[mid - 1]
                        val (x2, y2) = screenPts[mid]
                        drawChevron(canvas, (x1 + x2) / 2f, (y1 + y2) / 2f, atan2(y2 - y1, x2 - x1))
                    }
                }
            }
        }

        private fun drawChevron(canvas: Canvas, cx: Float, cy: Float, angle: Float) {
            val size = 14f
            val p = Path()
            p.moveTo(cx + cos(angle) * size, cy + sin(angle) * size)
            p.lineTo(cx + cos(angle + 2.4f) * size, cy + sin(angle + 2.4f) * size)
            p.lineTo(cx + cos(angle - 2.4f) * size, cy + sin(angle - 2.4f) * size)
            p.close()
            canvas.drawPath(p, arrowPaint)
        }

        private fun drawCalibrationGrid(canvas: Canvas, mapper: HomographyMapper, w: Float, h: Float) {
            // 4 rows x 9 cols grid lines
            for (r in 0..4) {
                val v = r / 4f
                val (x0, y0) = mapper.projectNormalized(0f, v)
                val (x1, y1) = mapper.projectNormalized(1f, v)
                canvas.drawLine(x0 * w, y0 * h, x1 * w, y1 * h, gridPaint)
            }
            for (c in 0..9) {
                val u = c / 9f
                val (x0, y0) = mapper.projectNormalized(u, 0f)
                val (x1, y1) = mapper.projectNormalized(u, 1f)
                canvas.drawLine(x0 * w, y0 * h, x1 * w, y1 * h, gridPaint)
            }

            val corners = listOf(
                quad.tlX * w to quad.tlY * h,
                quad.trX * w to quad.trY * h,
                quad.brX * w to quad.brY * h,
                quad.blX * w to quad.blY * h
            )
            for ((cx, cy) in corners) {
                canvas.drawCircle(cx, cy, 28f, handlePaint)
                canvas.drawCircle(cx, cy, 28f, handleStroke)
            }
        }

        private fun drawCalibrationControls(canvas: Canvas, w: Float) {
            val pillTop = 48f
            val pillHeight = 92f
            doneBtnRect.set(w / 2f - 260f, pillTop, w / 2f - 16f, pillTop + pillHeight)
            resetBtnRect.set(w / 2f + 16f, pillTop, w / 2f + 260f, pillTop + pillHeight)

            canvas.drawRoundRect(doneBtnRect, 24f, 24f, pillBgPaint)
            canvas.drawRoundRect(resetBtnRect, 24f, 24f, pillBgPaint)
            canvas.drawText("✓ 完成校准", doneBtnRect.centerX(), doneBtnRect.centerY() + 12f, textPaint)
            canvas.drawText("↺ 恢复默认", resetBtnRect.centerX(), resetBtnRect.centerY() + 12f, textPaint)
        }

        @SuppressLint("ClickableViewAccessibility")
        override fun onTouchEvent(event: MotionEvent): Boolean {
            if (!calibrating) return false
            val w = width.toFloat().coerceAtLeast(1f)
            val h = height.toFloat().coerceAtLeast(1f)
            val x = event.x
            val y = event.y

            when (event.action) {
                MotionEvent.ACTION_DOWN -> {
                    if (doneBtnRect.contains(x, y)) {
                        setCalibrationMode(false)
                        onCalibrationDone()
                        return true
                    }
                    if (resetBtnRect.contains(x, y)) {
                        quad = calibrationStore.reset(width, height)
                        invalidate()
                        return true
                    }
                    val corners = listOf(
                        quad.tlX * w to quad.tlY * h,
                        quad.trX * w to quad.trY * h,
                        quad.brX * w to quad.brY * h,
                        quad.blX * w to quad.blY * h
                    )
                    activeCorner = corners.indexOfFirst { (cx, cy) -> hypot(x - cx, y - cy) <= 72f }
                    return activeCorner >= 0
                }
                MotionEvent.ACTION_MOVE -> {
                    if (activeCorner < 0) return false
                    val nx = (x / w).coerceIn(0.02f, 0.98f)
                    val ny = (y / h).coerceIn(0.02f, 0.98f)
                    quad = when (activeCorner) {
                        0 -> quad.copy(tlX = nx, tlY = ny)
                        1 -> quad.copy(trX = nx, trY = ny)
                        2 -> quad.copy(brX = nx, brY = ny)
                        3 -> quad.copy(blX = nx, blY = ny)
                        else -> quad
                    }
                    invalidate()
                    return true
                }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                    activeCorner = -1
                    return true
                }
            }
            return false
        }
    }

    companion object {
        private const val NORMAL_FLAGS =
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE or
                WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or
                WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS

        private const val CALIB_FLAGS =
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or
                WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS
    }
}
