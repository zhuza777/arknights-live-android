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

    @Test
    fun snapshotParsesBossCombatPlayerAndOperatorDps() {
        val raw = """
            {
              "phase": "BOSS_COMBAT",
              "round": 14,
              "statusLabel": "R14 Boss 作战",
              "bossDamageBar": {
                "round": 14,
                "currentDamage": 1285000,
                "bossMaxHp": 3000000,
                "teamTotalDamage": 2500000,
                "dpsSeconds": 60.0,
                "hpSharePct": 42.8,
                "rank": 1,
                "players": [
                  { "seat": 1, "nick": "玩家A", "isSelf": true, "damage": 1285000, "dps": 21417, "teamPct": 51.4, "poolPct": 42.8 },
                  { "seat": 2, "nick": "玩家B", "isSelf": false, "damage": 1215000, "dps": 20250, "teamPct": 48.6, "poolPct": 40.5 }
                ],
                "operators": [
                  { "seat": 1, "isSelf": true, "name": "玛恩纳", "damage": 582000, "dps": 9700, "seatPct": 45.3, "teamPct": 23.3 }
                ]
              }
            }
        """.trimIndent()
        val snap = EngineSnapshot.fromJson(raw)
        assertEquals(OverlayPhase.BOSS_COMBAT, snap.phase)
        assertEquals(2, snap.bossDamageBar?.players?.size)
        assertEquals(51.4, snap.bossDamageBar?.players?.get(0)?.teamPct ?: 0.0, 0.01)
        assertEquals("玛恩纳", snap.bossDamageBar?.operators?.get(0)?.name)
        assertEquals(9700L, snap.bossDamageBar?.operators?.get(0)?.dps)
    }
}
