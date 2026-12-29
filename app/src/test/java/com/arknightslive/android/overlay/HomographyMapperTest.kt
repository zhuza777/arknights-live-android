package com.arknightslive.android.overlay

import com.arknightslive.android.model.BoardQuad
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Test

class HomographyMapperTest {

    @Test
    fun mapsUnitSquareCornersExactlyToCalibratedQuad() {
        val quad = BoardQuad(
            tlX = 0.292f, tlY = 0.188f,
            trX = 0.772f, trY = 0.188f,
            brX = 0.790f, brY = 0.524f,
            blX = 0.268f, blY = 0.524f
        )
        val mapper = HomographyMapper(quad)

        val tl = mapper.projectNormalized(0f, 0f)
        val tr = mapper.projectNormalized(1f, 0f)
        val br = mapper.projectNormalized(1f, 1f)
        val bl = mapper.projectNormalized(0f, 1f)

        assertEquals(0.292f, tl.first, 1e-3f)
        assertEquals(0.188f, tl.second, 1e-3f)
        assertEquals(0.772f, tr.first, 1e-3f)
        assertEquals(0.188f, tr.second, 1e-3f)
        assertEquals(0.790f, br.first, 1e-3f)
        assertEquals(0.524f, br.second, 1e-3f)
        assertEquals(0.268f, bl.first, 1e-3f)
        assertEquals(0.524f, bl.second, 1e-3f)
    }

    @Test
    fun mapsCenterWithinPerspectiveTrapezoidWithoutNaN() {
        val quad = BoardQuad(
            tlX = 0.292f, tlY = 0.188f,
            trX = 0.772f, trY = 0.188f,
            brX = 0.790f, brY = 0.524f,
            blX = 0.268f, blY = 0.524f
        )
        val mapper = HomographyMapper(quad)
        val center = mapper.projectNormalized(0.5f, 0.5f)
        assertFalse(center.first.isNaN() || center.first.isInfinite())
        assertFalse(center.second.isNaN() || center.second.isInfinite())
        assertEquals(0.531f, center.first, 0.02f)
        assertEquals(0.356f, center.second, 0.03f)
    }

    @Test
    fun degenerateQuadFallsBackSafelyWithoutNaN() {
        val collapsed = BoardQuad(0.5f, 0.5f, 0.5f, 0.5f, 0.5f, 0.5f, 0.5f, 0.5f)
        val mapper = HomographyMapper(collapsed)
        val pt = mapper.projectNormalized(0.5f, 0.5f)
        assertNotNull(pt)
        assertFalse(pt.first.isNaN() || pt.first.isInfinite())
        assertFalse(pt.second.isNaN() || pt.second.isInfinite())
    }

    @Test
    fun aspectBucketSeparatesPhoneAndTabletRatios() {
        assertEquals("16_10", BoardCalibrationStore.aspectBucket(2560, 1600))
        assertEquals("16_9", BoardCalibrationStore.aspectBucket(1920, 1080))
        assertEquals("20_9", BoardCalibrationStore.aspectBucket(2400, 1080))
        assertEquals("4_3", BoardCalibrationStore.aspectBucket(2048, 1536))
    }
}
