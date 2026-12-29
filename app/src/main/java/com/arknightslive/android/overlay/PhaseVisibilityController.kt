package com.arknightslive.android.overlay

import com.arknightslive.android.model.EngineSnapshot
import com.arknightslive.android.model.OverlayPhase
import com.arknightslive.android.model.PanelMode
import kotlin.math.ceil

data class UiRenderState(
    val showPanel: Boolean,
    val panelCollapsed: Boolean,
    val panelMode: PanelMode,
    val openingRemainSec: Int,
    val showPaths: Boolean,
    val snapshot: EngineSnapshot?
)

/**
 * Pure state machine governing what the functional overlay panel and path projection layer display
 * at each round phase, honoring user toggles from the AssistiveTouch ball and `—` minimize bar.
 */
class PhaseVisibilityController(
    private var openingDurationSec: Int = 5
) {
    private var snapshot: EngineSnapshot? = null
    private var pathsEnabled: Boolean = true
    private var panelEnabled: Boolean = true
    private var minimized: Boolean = false

    private var openingDeadlineMs: Long? = null
    private var openingDismissed: Boolean = false
    private var lastPhase: OverlayPhase = OverlayPhase.IDLE

    fun setOpeningDurationSec(sec: Int) {
        openingDurationSec = sec.coerceIn(2, 15)
    }

    fun onSnapshot(next: EngineSnapshot, nowMs: Long): UiRenderState {
        val prevPhase = lastPhase
        snapshot = next
        lastPhase = next.phase

        when (next.phase) {
            OverlayPhase.OPENING -> {
                if (prevPhase != OverlayPhase.OPENING) {
                    openingDismissed = false
                    openingDeadlineMs = nowMs + openingDurationSec * 1000L
                }
            }
            else -> {
                // Early transition out of OPENING cancels the 5s timer immediately
                openingDeadlineMs = null
                openingDismissed = false
            }
        }
        return computeState(nowMs)
    }

    fun onTick(nowMs: Long): UiRenderState {
        val deadline = openingDeadlineMs
        if (lastPhase == OverlayPhase.OPENING && deadline != null && nowMs >= deadline) {
            openingDeadlineMs = null
            openingDismissed = true
        }
        return computeState(nowMs)
    }

    fun setMinimized(collapsed: Boolean, nowMs: Long = System.currentTimeMillis()): UiRenderState {
        minimized = collapsed
        return computeState(nowMs)
    }

    fun setPathsEnabled(enabled: Boolean, nowMs: Long = System.currentTimeMillis()): UiRenderState {
        pathsEnabled = enabled
        return computeState(nowMs)
    }

    fun setPanelEnabled(enabled: Boolean, nowMs: Long = System.currentTimeMillis()): UiRenderState {
        panelEnabled = enabled
        if (enabled && lastPhase == OverlayPhase.OPENING && openingDismissed) {
            openingDismissed = false
            openingDeadlineMs = nowMs + openingDurationSec * 1000L
        }
        return computeState(nowMs)
    }

    fun reopenOpeningEnemies(nowMs: Long = System.currentTimeMillis()): UiRenderState {
        panelEnabled = true
        minimized = false
        openingDismissed = false
        openingDeadlineMs = nowMs + openingDurationSec * 1000L
        return computeState(nowMs)
    }

    fun isPathsEnabled(): Boolean = pathsEnabled
    fun isPanelEnabled(): Boolean = panelEnabled
    fun isMinimized(): Boolean = minimized

    private fun computeState(nowMs: Long): UiRenderState {
        val snap = snapshot
        val phase = snap?.phase ?: OverlayPhase.IDLE

        val (panelMode, autoShowPaths) = when (phase) {
            OverlayPhase.OPENING -> {
                val showOpening = !openingDismissed && (snap?.openingEnemies?.isNotEmpty() == true || snap?.banPoolNames?.isNotEmpty() == true)
                (if (showOpening) PanelMode.OPENING else PanelMode.HIDDEN) to false
            }
            OverlayPhase.NORMAL_PREP -> PanelMode.NORMAL_PREP to true
            OverlayPhase.NORMAL_COMBAT -> PanelMode.HIDDEN to false
            OverlayPhase.BOSS_PREP -> PanelMode.BOSS_PREP to true
            OverlayPhase.BOSS_COMBAT -> PanelMode.BOSS_COMBAT to false
            OverlayPhase.IDLE -> PanelMode.HIDDEN to false
        }

        val remainSec = if (panelMode == PanelMode.OPENING && openingDeadlineMs != null) {
            ceil(((openingDeadlineMs!! - nowMs).coerceAtLeast(0L)) / 1000.0).toInt()
        } else {
            0
        }

        val showPanel = panelEnabled && panelMode != PanelMode.HIDDEN
        val hasRoutes = snap?.routes?.isNotEmpty() == true
        val showPaths = pathsEnabled && autoShowPaths && hasRoutes

        return UiRenderState(
            showPanel = showPanel,
            panelCollapsed = minimized,
            panelMode = panelMode,
            openingRemainSec = remainSec,
            showPaths = showPaths,
            snapshot = snap
        )
    }
}
