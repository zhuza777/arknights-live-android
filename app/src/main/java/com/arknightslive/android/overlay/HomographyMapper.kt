package com.arknightslive.android.overlay

import com.arknightslive.android.model.BoardQuad
import kotlin.math.abs

/**
 * 2D projective homography mapping normalized board coordinates (u, v) in [0..1]
 * onto calibrated normalized screen coordinates (x, y) in [0..1].
 * Mirrors `ui/shared/board-projection.ts`.
 */
class HomographyMapper(private val quad: BoardQuad) {

    private val h: DoubleArray = computeUnitSquareHomography(quad)

    fun projectNormalized(u: Float, v: Float): Pair<Float, Float> {
        val du = u.toDouble()
        val dv = v.toDouble()
        val w = h[6] * du + h[7] * dv + h[8]
        val inv = if (abs(w) < 1e-9) 1.0 else 1.0 / w
        val x = ((h[0] * du + h[1] * dv + h[2]) * inv).toFloat()
        val y = ((h[3] * du + h[4] * dv + h[5]) * inv).toFloat()
        if (x.isNaN() || x.isInfinite() || y.isNaN() || y.isInfinite()) {
            return quad.tlX to quad.tlY
        }
        return x.coerceIn(-0.5f, 1.5f) to y.coerceIn(-0.5f, 1.5f)
    }

    companion object {
        private fun computeUnitSquareHomography(q: BoardQuad): DoubleArray {
            val srcX = doubleArrayOf(0.0, 1.0, 1.0, 0.0)
            val srcY = doubleArrayOf(0.0, 0.0, 1.0, 1.0)
            val dstX = doubleArrayOf(q.tlX.toDouble(), q.trX.toDouble(), q.brX.toDouble(), q.blX.toDouble())
            val dstY = doubleArrayOf(q.tlY.toDouble(), q.trY.toDouble(), q.brY.toDouble(), q.blY.toDouble())

            val a = Array(8) { DoubleArray(9) }
            for (i in 0 until 4) {
                val sx = srcX[i]
                val sy = srcY[i]
                val dx = dstX[i]
                val dy = dstY[i]

                val r1 = i * 2
                a[r1][0] = sx; a[r1][1] = sy; a[r1][2] = 1.0
                a[r1][6] = -dx * sx; a[r1][7] = -dx * sy; a[r1][8] = dx

                val r2 = i * 2 + 1
                a[r2][3] = sx; a[r2][4] = sy; a[r2][5] = 1.0
                a[r2][6] = -dy * sx; a[r2][7] = -dy * sy; a[r2][8] = dy
            }

            val solved = solveLinear8(a)
                ?: return doubleArrayOf(
                    0.0, 0.0, q.tlX.toDouble(),
                    0.0, 0.0, q.tlY.toDouble(),
                    0.0, 0.0, 1.0
                )
            return doubleArrayOf(
                solved[0], solved[1], solved[2],
                solved[3], solved[4], solved[5],
                solved[6], solved[7], 1.0
            )
        }

        private fun solveLinear8(m: Array<DoubleArray>): DoubleArray? {
            val n = 8
            for (col in 0 until n) {
                var pivot = col
                for (r in col + 1 until n) {
                    if (abs(m[r][col]) > abs(m[pivot][col])) pivot = r
                }
                if (abs(m[pivot][col]) < 1e-12) return null
                if (pivot != col) {
                    val tmp = m[col]
                    m[col] = m[pivot]
                    m[pivot] = tmp
                }
                val div = m[col][col]
                for (j in col..n) m[col][j] /= div
                for (r in 0 until n) {
                    if (r == col) continue
                    val factor = m[r][col]
                    if (abs(factor) < 1e-12) continue
                    for (j in col..n) m[r][j] -= factor * m[col][j]
                }
            }
            return DoubleArray(n) { r -> m[r][n] }
        }
    }
}
