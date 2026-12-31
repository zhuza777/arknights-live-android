package com.arknightslive.android.model

import org.json.JSONArray
import org.json.JSONObject

enum class OverlayPhase {
    IDLE,
    OPENING,
    NORMAL_PREP,
    NORMAL_COMBAT,
    BOSS_PREP,
    BOSS_COMBAT
}

enum class PanelMode {
    HIDDEN,
    OPENING,
    NORMAL_PREP,
    BOSS_PREP,
    BOSS_COMBAT
}

data class SimDeathStat(
    val name: String,
    val deadRate: Double,
    val elite: Boolean = false
)

data class SimPredictData(
    val status: String, // "idle" | "running" | "ready" | "error"
    val round: Int,
    val seeds: Int,
    val clearProb: Double,
    val leakProb: Double,
    val meanLeaks: Double,
    val topDeaths: List<SimDeathStat> = emptyList(),
    val summary: String = "",
    val diagnosis: String = "",
    val bountyText: String = "",
    val bountySecure: Boolean = false
)

data class BossPredictData(
    val status: String, // "idle" | "running" | "ready" | "error"
    val round: Int,
    val minDamage: Long,
    val maxDamage: Long,
    val meanDamage: Long,
    val hpSharePct: Double,
    val rank: Int? = null,
    val capWarn27w: Int = 0,
    val capWarn30w: Int = 0,
    val deadWarnNames: List<String> = emptyList(),
    val progressText: String = ""
)

data class BossPlayerDps(
    val seat: Int,
    val nick: String,
    val isSelf: Boolean,
    val damage: Long,
    val dps: Long,
    val teamPct: Double,
    val poolPct: Double
)

data class BossOperatorDps(
    val seat: Int,
    val isSelf: Boolean,
    val name: String,
    val damage: Long,
    val dps: Long,
    val seatPct: Double,
    val teamPct: Double
)

data class BossDamageBarData(
    val round: Int,
    val currentDamage: Long,
    val bossMaxHp: Long,
    val hpSharePct: Double,
    val rank: Int? = null,
    val teamTotalDamage: Long = 0L,
    val dpsSeconds: Double = 0.0,
    val players: List<BossPlayerDps> = emptyList(),
    val operators: List<BossOperatorDps> = emptyList()
)

data class RoundStackItem(
    val id: String,
    val name: String,
    val delta: Int,
    val total: Int
)

data class EnemyPreviewItem(
    val id: String,
    val name: String,
    val count: Int,
    val isBounty: Boolean = false,
    val isBoss: Boolean = false,
    val isAir: Boolean = false
)

data class WavePlanRound(
    val round: Int,
    val typeName: String,
    val hasAir: Boolean,
    val isBoss: Boolean,
    val enemies: List<EnemyPreviewItem>
)

data class RoutePoint(
    val u: Float,
    val v: Float
)

data class RoutePolyline(
    val enemyId: String,
    val enemyName: String,
    val isBounty: Boolean,
    val points: List<RoutePoint>
)

data class BoardQuad(
    val tlX: Float, val tlY: Float,
    val trX: Float, val trY: Float,
    val brX: Float, val brY: Float,
    val blX: Float, val blY: Float
)

data class EngineSnapshot(
    val phase: OverlayPhase,
    val round: Int,
    val statusLabel: String,
    val inDecision: Boolean = false,
    val banPoolNames: List<String> = emptyList(),
    val openingEnemies: List<EnemyPreviewItem> = emptyList(),
    val waveEnemies: List<EnemyPreviewItem> = emptyList(),
    val nextWaveRound: Int = 0,
    val nextWaveTypeName: String = "",
    val nextWaveEnemies: List<EnemyPreviewItem> = emptyList(),
    val matchWavePlan: List<WavePlanRound> = emptyList(),
    val roundStacks: List<RoundStackItem> = emptyList(),
    val simPredict: SimPredictData? = null,
    val bossPredict: BossPredictData? = null,
    val bossDamageBar: BossDamageBarData? = null,
    val routes: List<RoutePolyline> = emptyList()
) {
    companion object {
        fun fromJson(raw: String): EngineSnapshot {
            val obj = JSONObject(raw)
            val phaseStr = obj.optString("phase", "IDLE").uppercase()
            val phase = runCatching { OverlayPhase.valueOf(phaseStr) }.getOrDefault(OverlayPhase.IDLE)
            val round = obj.optInt("round", 0)
            val statusLabel = obj.optString("statusLabel", "待机")

            val banPool = parseStringList(obj.optJSONArray("banPoolNames"))
            val openingEnemies = parseEnemyList(obj.optJSONArray("openingEnemies"))
            val waveEnemies = parseEnemyList(obj.optJSONArray("waveEnemies"))
            val nextWaveRound = obj.optInt("nextWaveRound", 0)
            val nextWaveTypeName = obj.optString("nextWaveTypeName", "")
            val nextWaveEnemies = parseEnemyList(obj.optJSONArray("nextWaveEnemies"))
            val matchWavePlan = parseWavePlan(obj.optJSONArray("matchWavePlan"))
            val inDecision = obj.optBoolean("inDecision", false)
            val roundStacks = parseStackList(obj.optJSONArray("roundStacks"))
            val routes = parseRoutes(obj.optJSONArray("routes"))

            val simObj = obj.optJSONObject("simPredict")
            val simPredict = simObj?.let { s ->
                val deathsArr = s.optJSONArray("topDeaths")
                val deaths = mutableListOf<SimDeathStat>()
                if (deathsArr != null) {
                    for (i in 0 until deathsArr.length()) {
                        val d = deathsArr.optJSONObject(i) ?: continue
                        deaths.add(
                            SimDeathStat(
                                name = d.optString("name", ""),
                                deadRate = d.optDouble("deadRate", 0.0),
                                elite = d.optBoolean("elite", false)
                            )
                        )
                    }
                }
                SimPredictData(
                    status = s.optString("status", "idle"),
                    round = s.optInt("round", round),
                    seeds = s.optInt("seeds", 12),
                    clearProb = s.optDouble("clearProb", 0.0),
                    leakProb = s.optDouble("leakProb", 0.0),
                    meanLeaks = s.optDouble("meanLeaks", 0.0),
                    topDeaths = deaths,
                    summary = s.optString("summary", ""),
                    diagnosis = s.optString("diagnosis", ""),
                    bountyText = s.optString("bountyText", ""),
                    bountySecure = s.optBoolean("bountySecure", false)
                )
            }

            val bossObj = obj.optJSONObject("bossPredict")
            val bossPredict = bossObj?.let { b ->
                BossPredictData(
                    status = b.optString("status", "idle"),
                    round = b.optInt("round", round),
                    minDamage = b.optLong("minDamage", 0L),
                    maxDamage = b.optLong("maxDamage", 0L),
                    meanDamage = b.optLong("meanDamage", 0L),
                    hpSharePct = b.optDouble("hpSharePct", 0.0),
                    rank = if (b.has("rank") && !b.isNull("rank")) b.optInt("rank") else null,
                    capWarn27w = b.optInt("capWarn27w", 0),
                    capWarn30w = b.optInt("capWarn30w", 0),
                    deadWarnNames = parseStringList(b.optJSONArray("deadWarnNames")),
                    progressText = b.optString("progressText", "")
                )
            }

            val barObj = obj.optJSONObject("bossDamageBar")
            val bossDamageBar = barObj?.let { b ->
                val pArr = b.optJSONArray("players")
                val players = mutableListOf<BossPlayerDps>()
                if (pArr != null) {
                    for (i in 0 until pArr.length()) {
                        val p = pArr.optJSONObject(i) ?: continue
                        players.add(
                            BossPlayerDps(
                                seat = p.optInt("seat", 0),
                                nick = p.optString("nick", "${p.optInt("seat", 0)}P"),
                                isSelf = p.optBoolean("isSelf", false),
                                damage = p.optLong("damage", 0L),
                                dps = p.optLong("dps", 0L),
                                teamPct = p.optDouble("teamPct", 0.0),
                                poolPct = p.optDouble("poolPct", 0.0)
                            )
                        )
                    }
                }
                val opArr = b.optJSONArray("operators")
                val ops = mutableListOf<BossOperatorDps>()
                if (opArr != null) {
                    for (i in 0 until opArr.length()) {
                        val o = opArr.optJSONObject(i) ?: continue
                        ops.add(
                            BossOperatorDps(
                                seat = o.optInt("seat", 0),
                                isSelf = o.optBoolean("isSelf", false),
                                name = o.optString("name", "干员"),
                                damage = o.optLong("damage", 0L),
                                dps = o.optLong("dps", 0L),
                                seatPct = o.optDouble("seatPct", 0.0),
                                teamPct = o.optDouble("teamPct", 0.0)
                            )
                        )
                    }
                }
                BossDamageBarData(
                    round = b.optInt("round", round),
                    currentDamage = b.optLong("currentDamage", 0L),
                    bossMaxHp = b.optLong("bossMaxHp", 0L),
                    hpSharePct = b.optDouble("hpSharePct", 0.0),
                    rank = if (b.has("rank") && !b.isNull("rank")) b.optInt("rank") else null,
                    teamTotalDamage = b.optLong("teamTotalDamage", 0L),
                    dpsSeconds = b.optDouble("dpsSeconds", 0.0),
                    players = players,
                    operators = ops
                )
            }

            return EngineSnapshot(
                phase = phase,
                round = round,
                statusLabel = statusLabel,
                inDecision = inDecision,
                banPoolNames = banPool,
                openingEnemies = openingEnemies,
                waveEnemies = waveEnemies,
                nextWaveRound = nextWaveRound,
                nextWaveTypeName = nextWaveTypeName,
                nextWaveEnemies = nextWaveEnemies,
                matchWavePlan = matchWavePlan,
                roundStacks = roundStacks,
                simPredict = simPredict,
                bossPredict = bossPredict,
                bossDamageBar = bossDamageBar,
                routes = routes
            )
        }

        private fun parseStringList(arr: JSONArray?): List<String> {
            if (arr == null) return emptyList()
            val out = mutableListOf<String>()
            for (i in 0 until arr.length()) {
                val s = arr.optString(i, "")
                if (s.isNotEmpty()) out.add(s)
            }
            return out
        }

        private fun parseEnemyList(arr: JSONArray?): List<EnemyPreviewItem> {
            if (arr == null) return emptyList()
            val out = mutableListOf<EnemyPreviewItem>()
            for (i in 0 until arr.length()) {
                val e = arr.optJSONObject(i) ?: continue
                out.add(
                    EnemyPreviewItem(
                        id = e.optString("id", ""),
                        name = e.optString("name", ""),
                        count = e.optInt("count", 1),
                        isBounty = e.optBoolean("isBounty", false),
                        isBoss = e.optBoolean("isBoss", false),
                        isAir = e.optBoolean("isAir", false)
                    )
                )
            }
            return out
        }

        private fun parseWavePlan(arr: JSONArray?): List<WavePlanRound> {
            if (arr == null) return emptyList()
            val out = mutableListOf<WavePlanRound>()
            for (i in 0 until arr.length()) {
                val w = arr.optJSONObject(i) ?: continue
                val enemies = parseEnemyList(w.optJSONArray("enemies"))
                if (enemies.isEmpty()) continue
                out.add(
                    WavePlanRound(
                        round = w.optInt("round", 0),
                        typeName = w.optString("typeName", ""),
                        hasAir = w.optBoolean("hasAir", false),
                        isBoss = w.optBoolean("isBoss", false),
                        enemies = enemies
                    )
                )
            }
            return out
        }

        private fun parseStackList(arr: JSONArray?): List<RoundStackItem> {
            if (arr == null) return emptyList()
            val out = mutableListOf<RoundStackItem>()
            for (i in 0 until arr.length()) {
                val s = arr.optJSONObject(i) ?: continue
                out.add(
                    RoundStackItem(
                        id = s.optString("id", ""),
                        name = s.optString("name", ""),
                        delta = s.optInt("delta", 0),
                        total = s.optInt("total", 0)
                    )
                )
            }
            return out
        }

        private fun parseRoutes(arr: JSONArray?): List<RoutePolyline> {
            if (arr == null) return emptyList()
            val out = mutableListOf<RoutePolyline>()
            for (i in 0 until arr.length()) {
                val r = arr.optJSONObject(i) ?: continue
                val ptsArr = r.optJSONArray("points") ?: continue
                val pts = mutableListOf<RoutePoint>()
                for (j in 0 until ptsArr.length()) {
                    val p = ptsArr.optJSONObject(j) ?: continue
                    pts.add(RoutePoint(p.optDouble("u", 0.0).toFloat(), p.optDouble("v", 0.0).toFloat()))
                }
                if (pts.size >= 2) {
                    out.add(
                        RoutePolyline(
                            enemyId = r.optString("enemyId", ""),
                            enemyName = r.optString("enemyName", ""),
                            isBounty = r.optBoolean("isBounty", false),
                            points = pts
                        )
                    )
                }
            }
            return out
        }
    }
}

object GamePackages {
    const val OFFICIAL = "com.hypergryph.arknights"
    const val BILIBILI = "com.hypergryph.arknights.bilibili"
    val ALL = listOf(OFFICIAL, BILIBILI)

    val ROOM_PORTS = 6000..6009
    val BATTLE_PORTS = 6100..6109

    fun isTrackedPort(port: Int): Boolean = port in ROOM_PORTS || port in BATTLE_PORTS
}
