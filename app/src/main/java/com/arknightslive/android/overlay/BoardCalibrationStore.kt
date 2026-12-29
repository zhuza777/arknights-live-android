package com.arknightslive.android.overlay

import android.content.Context
import com.arknightslive.android.model.BoardQuad
import kotlin.math.max
import kotlin.math.min

/**
 * Persists calibrated 4-corner board quads keyed by screen aspect-ratio bucket,
 * so phones (20:9, 16:9) and tablets (16:10 Samsung Tab S9, 4:3) each remember their own calibration.
 */
class BoardCalibrationStore(context: Context) {
    private val prefs = context.getSharedPreferences("arknights_board_calib", Context.MODE_PRIVATE)

    fun load(width: Int, height: Int): BoardQuad {
        val bucket = aspectBucket(width, height)
        val raw = prefs.getString("quad_$bucket", null) ?: return defaultQuadForBucket(bucket)
        val parts = raw.split(",").mapNotNull { it.toFloatOrNull() }
        if (parts.size != 8) return defaultQuadForBucket(bucket)
        return BoardQuad(
            parts[0], parts[1],
            parts[2], parts[3],
            parts[4], parts[5],
            parts[6], parts[7]
        )
    }

    fun save(width: Int, height: Int, quad: BoardQuad) {
        val bucket = aspectBucket(width, height)
        val encoded = listOf(
            quad.tlX, quad.tlY,
            quad.trX, quad.trY,
            quad.brX, quad.brY,
            quad.blX, quad.blY
        ).joinToString(",")
        prefs.edit().putString("quad_$bucket", encoded).apply()
    }

    fun reset(width: Int, height: Int): BoardQuad {
        val bucket = aspectBucket(width, height)
        prefs.edit().remove("quad_$bucket").apply()
        return defaultQuadForBucket(bucket)
    }

    fun resetAll() {
        prefs.edit().clear().apply()
    }

    companion object {
        fun aspectBucket(width: Int, height: Int): String {
            val longSide = max(width, height).coerceAtLeast(1).toFloat()
            val shortSide = min(width, height).coerceAtLeast(1).toFloat()
            val ratio = longSide / shortSide
            return when {
                ratio < 1.45f -> "4_3"
                ratio < 1.68f -> "16_10"
                ratio < 1.95f -> "16_9"
                else -> "20_9"
            }
        }

        fun defaultQuadForBucket(bucket: String): BoardQuad {
            return when (bucket) {
                // Samsung Tab S9 (2560x1600, 16:10) calibrated against live Stronghold Protocol screenshot
                "16_10" -> BoardQuad(
                    tlX = 0.255f, tlY = 0.205f,
                    trX = 0.905f, trY = 0.205f,
                    brX = 0.945f, brY = 0.560f,
                    blX = 0.220f, blY = 0.560f
                )
                "4_3" -> BoardQuad(
                    tlX = 0.240f, tlY = 0.240f,
                    trX = 0.800f, trY = 0.240f,
                    brX = 0.820f, brY = 0.580f,
                    blX = 0.220f, blY = 0.580f
                )
                "20_9" -> BoardQuad(
                    tlX = 0.315f, tlY = 0.185f,
                    trX = 0.745f, trY = 0.185f,
                    brX = 0.762f, brY = 0.525f,
                    blX = 0.295f, blY = 0.525f
                )
                // Standard 16:9 calibrated from upstream board-projection.ts
                else -> BoardQuad(
                    tlX = 0.292f, tlY = 0.188f,
                    trX = 0.772f, trY = 0.188f,
                    brX = 0.790f, brY = 0.524f,
                    blX = 0.268f, blY = 0.524f
                )
            }
        }
    }
}
