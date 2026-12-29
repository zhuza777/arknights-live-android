package com.arknightslive.android.capture

import java.io.ByteArrayOutputStream
import java.util.TreeMap

/**
 * Per-session ordered TCP byte stream reassembler.
 * Handles in-order, out-of-order, and overlapping/duplicate retransmitted TCP segments
 * so upstream TLS/HTTP and game sockets always receive exact, uncorrupted byte order.
 */
class TcpStreamAssembler(initialExpectedSeq: Long) {
    var expectedSeq: Long = initialExpectedSeq and 0xFFFFFFFFL
        private set

    private val pending = TreeMap<Long, ByteArray>()
    private var pendingBytes = 0

    @Synchronized
    fun onSegment(seqNum: Long, payload: ByteArray): ByteArray {
        if (payload.isEmpty()) return ByteArray(0)
        val seq = seqNum and 0xFFFFFFFFL
        val rel = (seq - expectedSeq) and 0xFFFFFFFFL

        val out = ByteArrayOutputStream()

        if (rel == 0L) {
            out.write(payload)
            expectedSeq = (expectedSeq + payload.size) and 0xFFFFFFFFL
            drainPending(out)
        } else if (rel < 0x80000000L) {
            // Future out-of-order segment: buffer until gap is filled
            if (pending.size < MAX_PENDING && pendingBytes + payload.size <= MAX_PENDING_BYTES) {
                val existing = pending[seq]
                if (existing == null || payload.size > existing.size) {
                    if (existing != null) pendingBytes -= existing.size
                    pending[seq] = payload.copyOf()
                    pendingBytes += payload.size
                }
            }
        } else {
            // Retransmitted / overlapping old segment: emit only bytes beyond expectedSeq
            val past = ((expectedSeq - seq) and 0xFFFFFFFFL).toInt()
            if (past in 1 until payload.size) {
                val tail = payload.copyOfRange(past, payload.size)
                out.write(tail)
                expectedSeq = (expectedSeq + tail.size) and 0xFFFFFFFFL
                drainPending(out)
            }
        }

        return out.toByteArray()
    }

    private fun drainPending(out: ByteArrayOutputStream) {
        while (pending.isNotEmpty()) {
            val iter = pending.entries.iterator()
            var progressed = false
            while (iter.hasNext()) {
                val (segSeq, data) = iter.next()
                val rel = (segSeq - expectedSeq) and 0xFFFFFFFFL
                if (rel == 0L) {
                    iter.remove()
                    pendingBytes -= data.size
                    out.write(data)
                    expectedSeq = (expectedSeq + data.size) and 0xFFFFFFFFL
                    progressed = true
                } else if (rel >= 0x80000000L) {
                    iter.remove()
                    pendingBytes -= data.size
                    val past = ((expectedSeq - segSeq) and 0xFFFFFFFFL).toInt()
                    if (past in 1 until data.size) {
                        val tail = data.copyOfRange(past, data.size)
                        out.write(tail)
                        expectedSeq = (expectedSeq + tail.size) and 0xFFFFFFFFL
                        progressed = true
                    }
                }
            }
            if (!progressed) break
        }
    }

    companion object {
        private const val MAX_PENDING = 128
        private const val MAX_PENDING_BYTES = 512 * 1024
    }
}
