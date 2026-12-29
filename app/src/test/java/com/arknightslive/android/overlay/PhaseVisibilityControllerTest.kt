package com.arknightslive.android.overlay

import com.arknightslive.android.model.BossDamageBarData
import com.arknightslive.android.model.BossPredictData
import com.arknightslive.android.model.EnemyPreviewItem
import com.arknightslive.android.model.EngineSnapshot
import com.arknightslive.android.model.OverlayPhase
import com.arknightslive.android.model.PanelMode
import com.arknightslive.android.model.RoundStackItem
import com.arknightslive.android.model.RoutePoint
import com.arknightslive.android.model.RoutePolyline
import com.arknightslive.android.model.SimPredictData
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class PhaseVisibilityControllerTest {

    private val sampleRoute = RoutePolyline(
        enemyId = "enemy_1",
        enemyName = "源石虫",
        isBounty = false,
        points = listOf(RoutePoint(0.9f, 0.5f), RoutePoint(0.1f, 0.5f))
    )

    @Test
    fun openingShowsForConfiguredSecondsThenAutoHides() {
        val ctrl = PhaseVisibilityController(openingDurationSec = 5)
        val openingSnap = EngineSnapshot(
            phase = OverlayPhase.OPENING,
            round = 0,
            statusLabel = "赛前",
            openingEnemies = listOf(EnemyPreviewItem("e1", "大盾", 2))
        )

        var state = ctrl.onSnapshot(openingSnap, nowMs = 1000L)
        assertTrue(state.showPanel)
        assertEquals(PanelMode.OPENING, state.panelMode)
        assertEquals(5, state.openingRemainSec)
        assertFalse(state.showPaths)

        state = ctrl.onTick(nowMs = 3000L)
        assertTrue(state.showPanel)
        assertEquals(3, state.openingRemainSec)

        state = ctrl.onTick(nowMs = 6000L)
        assertFalse(state.showPanel)
        assertEquals(PanelMode.HIDDEN, state.panelMode)
    }

    @Test
    fun earlyTransitionToNormalPrepCancelsOpeningTimer() {
        val ctrl = PhaseVisibilityController(openingDurationSec = 5)
        ctrl.onSnapshot(
            EngineSnapshot(OverlayPhase.OPENING, 0, "赛前", openingEnemies = listOf(EnemyPreviewItem("e1", "大盾", 1))),
            nowMs = 1000L
        )

        val prepSnap = EngineSnapshot(
            phase = OverlayPhase.NORMAL_PREP,
            round = 1,
            statusLabel = "R1 休整",
            simPredict = SimPredictData("ready", 1, 12, 0.92, 0.08, 0.1),
            roundStacks = listOf(RoundStackItem("b1", "精准", 2, 4)),
            routes = listOf(sampleRoute)
        )
        var state = ctrl.onSnapshot(prepSnap, nowMs = 2000L)
        assertTrue(state.showPanel)
        assertEquals(PanelMode.NORMAL_PREP, state.panelMode)
        assertTrue(state.showPaths)

        // Past original 5s opening deadline, R1 prep stays visible
        state = ctrl.onTick(nowMs = 8000L)
        assertTrue(state.showPanel)
        assertEquals(PanelMode.NORMAL_PREP, state.panelMode)
    }

    @Test
    fun normalCombatAutoHidesPanelAndPaths() {
        val ctrl = PhaseVisibilityController(openingDurationSec = 5)
        val combatSnap = EngineSnapshot(
            phase = OverlayPhase.NORMAL_COMBAT,
            round = 3,
            statusLabel = "R3 作战",
            routes = listOf(sampleRoute)
        )
        val state = ctrl.onSnapshot(combatSnap, nowMs = 1000L)
        assertFalse(state.showPanel)
        assertFalse(state.showPaths)
    }

    @Test
    fun bossPrepShowsOnlyBossPredictMode() {
        val ctrl = PhaseVisibilityController(openingDurationSec = 5)
        val bossSnap = EngineSnapshot(
            phase = OverlayPhase.BOSS_PREP,
            round = 14,
            statusLabel = "R14 Boss 休整",
            roundStacks = listOf(RoundStackItem("b1", "精准", 3, 20)),
            bossPredict = BossPredictData("ready", 14, 1000000L, 1400000L, 1200000L, 38.0),
            routes = listOf(sampleRoute)
        )
        val state = ctrl.onSnapshot(bossSnap, nowMs = 1000L)
        assertTrue(state.showPanel)
        assertEquals(PanelMode.BOSS_PREP, state.panelMode)
        assertTrue(state.showPaths)
    }

    @Test
    fun bossCombatShowsSlimDamageBarAndHidesPaths() {
        val ctrl = PhaseVisibilityController(openingDurationSec = 5)
        val snap = EngineSnapshot(
            phase = OverlayPhase.BOSS_COMBAT,
            round = 14,
            statusLabel = "R14 作战",
            bossDamageBar = BossDamageBarData(14, 850000L, 3000000L, 28.3, 1),
            routes = listOf(sampleRoute)
        )
        val state = ctrl.onSnapshot(snap, nowMs = 1000L)
        assertTrue(state.showPanel)
        assertEquals(PanelMode.BOSS_COMBAT, state.panelMode)
        assertFalse(state.showPaths)
    }

    @Test
    fun manualMinimizeAndPathToggleRespectUserControl() {
        val ctrl = PhaseVisibilityController(openingDurationSec = 5)
        val prepSnap = EngineSnapshot(
            phase = OverlayPhase.NORMAL_PREP,
            round = 2,
            statusLabel = "R2 休整",
            routes = listOf(sampleRoute)
        )
        ctrl.onSnapshot(prepSnap, nowMs = 1000L)

        var state = ctrl.setMinimized(true)
        assertTrue(state.showPanel)
        assertTrue(state.panelCollapsed)

        state = ctrl.setPathsEnabled(false)
        assertFalse(state.showPaths)

        // Manual hide from control ball hides entire panel
        state = ctrl.setPanelEnabled(false)
        assertFalse(state.showPanel)
    }
}
