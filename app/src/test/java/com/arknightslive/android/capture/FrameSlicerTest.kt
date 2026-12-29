package com.arknightslive.android.capture

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Test
import java.nio.ByteBuffer
import java.nio.ByteOrder

class FrameSlicerTest {

    private fun encodeFrame(msg: Int, payload: ByteArray): ByteArray {
        val buf = ByteBuffer.allocate(8 + payload.size).order(ByteOrder.BIG_ENDIAN)
        buf.putInt(payload.size)
        buf.putInt(msg)
        buf.put(payload)
        return buf.array()
    }

    @Test
    fun slicesSingleCompleteFrame() {
        val slicer = FrameSlicer(dir = "s2c", port = 6101)
        val payload = byteArrayOf(1, 2, 3, 4, 5)
        val frames = slicer.feed(encodeFrame(306, payload), 1000L)

        assertEquals(1, frames.size)
        assertEquals(306, frames[0].msg)
        assertEquals("s2c", frames[0].dir)
        assertEquals(6101, frames[0].port)
        assertArrayEquals(payload, frames[0].payload)
    }

    @Test
    fun reassemblesFrameSplitAcrossThreeChunks() {
        val slicer = FrameSlicer(dir = "c2s", port = 6001)
        val payload = "arknights-live-frame".toByteArray()
        val raw = encodeFrame(300, payload)

        val out1 = slicer.feed(raw.copyOfRange(0, 3), 10L)
        val out2 = slicer.feed(raw.copyOfRange(3, 11), 20L)
        val out3 = slicer.feed(raw.copyOfRange(11, raw.size), 30L)

        assertEquals(0, out1.size)
        assertEquals(0, out2.size)
        assertEquals(1, out3.size)
        assertEquals(300, out3[0].msg)
        assertEquals(30L, out3[0].timestampMs)
        assertArrayEquals(payload, out3[0].payload)
    }

    @Test
    fun emitsMultipleCoalescedFramesFromOneChunk() {
        val slicer = FrameSlicer(dir = "s2c", port = 6100)
        val f1 = encodeFrame(302, byteArrayOf(9, 8))
        val f2 = encodeFrame(354, byteArrayOf(7, 6, 5))
        val combined = f1 + f2

        val frames = slicer.feed(combined, 500L)
        assertEquals(2, frames.size)
        assertEquals(302, frames[0].msg)
        assertArrayEquals(byteArrayOf(9, 8), frames[0].payload)
        assertEquals(354, frames[1].msg)
        assertArrayEquals(byteArrayOf(7, 6, 5), frames[1].payload)
    }

    @Test
    fun resetsCleanlyOnCorruptedOversizedLength() {
        val slicer = FrameSlicer(dir = "s2c", port = 6102)
        val corrupt = ByteBuffer.allocate(12).order(ByteOrder.BIG_ENDIAN)
            .putInt(999999)
            .putInt(1)
            .putInt(2)
            .array()

        val out1 = slicer.feed(corrupt, 100L)
        assertEquals(0, out1.size)
        assertEquals(1, slicer.resets)

        val valid = encodeFrame(306, byteArrayOf(42))
        val out2 = slicer.feed(valid, 200L)
        assertEquals(1, out2.size)
        assertEquals(306, out2[0].msg)
        assertArrayEquals(byteArrayOf(42), out2[0].payload)
    }
}
