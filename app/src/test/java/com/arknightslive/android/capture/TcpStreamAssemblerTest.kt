package com.arknightslive.android.capture

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Test

class TcpStreamAssemblerTest {

    @Test
    fun reordersOutOfOrderClientSegmentsIntoContiguousStream() {
        val asm = TcpStreamAssembler(initialExpectedSeq = 1000L)

        // Segment 2 arrives before Segment 1
        val out1 = asm.onSegment(1005L, "WORLD".toByteArray())
        assertEquals(0, out1.size)
        assertEquals(1000L, asm.expectedSeq)

        // Segment 1 arrives -> emits both HELLO and WORLD in order
        val out2 = asm.onSegment(1000L, "HELLO".toByteArray())
        assertArrayEquals("HELLOWORLD".toByteArray(), out2)
        assertEquals(1010L, asm.expectedSeq)
    }

    @Test
    fun trimsOverlappingRetransmittedSegmentWithoutDuplicatingBytes() {
        val asm = TcpStreamAssembler(initialExpectedSeq = 500L)
        val out1 = asm.onSegment(500L, "ABCD".toByteArray())
        assertArrayEquals("ABCD".toByteArray(), out1)
        assertEquals(504L, asm.expectedSeq)

        // Retransmit overlapping last 2 bytes + 2 new bytes
        val out2 = asm.onSegment(502L, "CDEF".toByteArray())
        assertArrayEquals("EF".toByteArray(), out2)
        assertEquals(506L, asm.expectedSeq)
    }

    @Test
    fun ignoresPureDuplicateRetransmission() {
        val asm = TcpStreamAssembler(initialExpectedSeq = 100L)
        asm.onSegment(100L, "TLS".toByteArray())
        val dup = asm.onSegment(100L, "TLS".toByteArray())
        assertEquals(0, dup.size)
        assertEquals(103L, asm.expectedSeq)
    }
}
