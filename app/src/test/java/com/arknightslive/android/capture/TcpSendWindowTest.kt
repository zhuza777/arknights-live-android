package com.arknightslive.android.capture

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class TcpSendWindowTest {

    @Test
    fun tracksInFlightBytesAndPrunesOnAck() {
        val win = TcpSendWindow(initialSeq = 1000L, maxWindowBytes = 4096)
        val seq1 = win.recordSent(ByteArray(1000) { 1 }, nowMs = 100L)
        val seq2 = win.recordSent(ByteArray(1000) { 2 }, nowMs = 100L)
        assertEquals(1000L, seq1)
        assertEquals(2000L, seq2)
        assertEquals(2000, win.inFlightBytes())

        // Client ACKs first 1000 bytes
        val dupRetrans = win.onAck(ackNum = 2000L, advertisedWindow = 65535)
        assertEquals(null, dupRetrans)
        assertEquals(1000, win.inFlightBytes())

        // Client ACKs all 2000 bytes
        win.onAck(ackNum = 3000L, advertisedWindow = 65535)
        assertEquals(0, win.inFlightBytes())
    }

    @Test
    fun triggersFastRetransmitOnThreeDuplicateAcks() {
        val win = TcpSendWindow(initialSeq = 5000L, maxWindowBytes = 8192)
        val seg1 = "SEGMENT_ONE".toByteArray()
        val seg2 = "SEGMENT_TWO".toByteArray()
        win.recordSent(seg1, nowMs = 100L)
        win.recordSent(seg2, nowMs = 100L)

        // 3 duplicate ACKs stuck at 5000 -> fast retransmit seg1
        assertEquals(null, win.onAck(5000L, 65535))
        assertEquals(null, win.onAck(5000L, 65535))
        val retransmit = win.onAck(5000L, 65535)
        assertTrue(retransmit != null)
        assertEquals(5000L, retransmit!!.first)
        assertArrayEquals(seg1, retransmit.second)
    }

    @Test
    fun returnsExpiredUnackedSegmentOnTimeout() {
        val win = TcpSendWindow(initialSeq = 100L, maxWindowBytes = 4096)
        val data = "HELLO".toByteArray()
        win.recordSent(data, nowMs = 1000L)

        assertEquals(0, win.collectExpired(nowMs = 1200L, rtoMs = 500L).size)
        val expired = win.collectExpired(nowMs = 1600L, rtoMs = 500L)
        assertEquals(1, expired.size)
        assertEquals(100L, expired[0].first)
        assertArrayEquals(data, expired[0].second)
    }

    @Test
    fun respectsClientWindowBackpressure() {
        val win = TcpSendWindow(initialSeq = 100L, maxWindowBytes = 2048)
        win.onAck(100L, advertisedWindow = 1024)
        assertTrue(win.canSend(512))
        win.recordSent(ByteArray(1024), nowMs = 100L)
        assertFalse(win.canSend(512))
    }
}
