package com.arknightslive.android

import com.arknightslive.android.model.EngineSnapshot
import com.arknightslive.android.model.GamePackages
import com.arknightslive.android.model.OverlayPhase
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class SanityTest {
    @Test
    fun trackedPortsMatchRoomAndBattleRanges() {
        assertTrue(GamePackages.isTrackedPort(6000))
        assertTrue(GamePackages.isTrackedPort(6009))
        assertTrue(GamePackages.isTrackedPort(6100))
        assertTrue(GamePackages.isTrackedPort(6109))
        assertFalse(GamePackages.isTrackedPort(443))
        assertFalse(GamePackages.isTrackedPort(6010))
    }

    @Test
    fun snapshotParsesBossPredictJson() {
        val raw = """
            {
              "phase": "BOSS_PREP",
              "round": 14,
              "statusLabel": "R14 休整",
              "bossPredict": {
                "status": "ready",
                "round": 14,
                "minDamage": 1200000,
                "maxDamage": 1500000,
                "meanDamage": 1350000,
                "hpSharePct": 42.5,
                "capWarn27w": 2,
                "capWarn30w": 1
              }
            }
        """.trimIndent()
        val snap = EngineSnapshot.fromJson(raw)
        assertEquals(OverlayPhase.BOSS_PREP, snap.phase)
        assertEquals(14, snap.round)
        assertEquals(1350000L, snap.bossPredict?.meanDamage)
        assertEquals(1, snap.bossPredict?.capWarn30w)
    }
}
