package com.arknightslive.android.capture

import java.util.TreeMap

/**
 * Per-session downstream TCP sliding window with ACK pruning, fast retransmit (3 dup ACKs),
 * and RTO timeout retransmission. Prevents large HTTPS/config responses from overflowing
 * Android's TUN buffer or stalling when a packet is dropped.
 */
class TcpSendWindow(
    initialSeq: Long,
    private val maxWindowBytes: Int = 32 * 1024
) {
    private data class UnackedSegment(
        val seq: Long,
        val payload: ByteArray,
        var lastSentMs: Long
    )

    private val unacked = TreeMap<Long, UnackedSegment>()
    private var nextSeq: Long = initialSeq and 0xFFFFFFFFL
    private var lastAck: Long = initialSeq and 0xFFFFFFFFL
    private var dupAckCount: Int = 0
    private var clientWindow: Int = 65535
    private var inFlight: Int = 0

    @Synchronized
    fun currentNextSeq(): Long = nextSeq

    @Synchronized
    fun advanceSeq(delta: Long): Long {
        val cur = nextSeq
        nextSeq = (nextSeq + delta) and 0xFFFFFFFFL
        return cur
    }

    @Synchronized
    fun inFlightBytes(): Int = inFlight

    @Synchronized
    fun canSend(nextBytes: Int): Boolean {
        val effectiveCap = minOf(maxWindowBytes, clientWindow.coerceAtLeast(1360))
        return inFlight == 0 || (inFlight + nextBytes <= effectiveCap)
    }

    @Synchronized
    fun recordSent(payload: ByteArray, nowMs: Long): Long {
        val seq = nextSeq
        nextSeq = (nextSeq + payload.size) and 0xFFFFFFFFL
        unacked[seq] = UnackedSegment(seq, payload, nowMs)
        inFlight += payload.size
        return seq
    }

    /**
     * Processes an incoming client ACK. Returns a (seq, payload) pair to immediately
     * fast-retransmit if 3 duplicate ACKs are observed, otherwise null.
     */
    @Synchronized
    fun onAck(ackNum: Long, advertisedWindow: Int): Pair<Long, ByteArray>? {
        val ack = ackNum and 0xFFFFFFFFL
        if (advertisedWindow > 0) {
            clientWindow = advertisedWindow
        }

        val advance = (ack - lastAck) and 0xFFFFFFFFL
        if (advance == 0L) {
            if (unacked.isNotEmpty()) {
                dupAckCount += 1
                if (dupAckCount == 3) {
                    val first = unacked.firstEntry()?.value
                    if (first != null) {
                        return first.seq to first.payload
                    }
                }
            }
            return null
        }

        if (advance < 0x80000000L) {
            lastAck = ack
            dupAckCount = 0
            val iter = unacked.entries.iterator()
            while (iter.hasNext()) {
                val seg = iter.next().value
                val segEnd = (seg.seq + seg.payload.size) and 0xFFFFFFFFL
                val remaining = (segEnd - ack) and 0xFFFFFFFFL
                if (remaining == 0L || remaining >= 0x80000000L) {
                    inFlight = (inFlight - seg.payload.size).coerceAtLeast(0)
                    iter.remove()
                }
            }
        }
        return null
    }

    @Synchronized
    fun collectExpired(nowMs: Long, rtoMs: Long = 600L): List<Pair<Long, ByteArray>> {
        if (unacked.isEmpty()) return emptyList()
        val out = mutableListOf<Pair<Long, ByteArray>>()
        for (seg in unacked.values) {
            if (nowMs - seg.lastSentMs >= rtoMs) {
                seg.lastSentMs = nowMs
                out.add(seg.seq to seg.payload)
                if (out.size >= 4) break
            }
        }
        return out
    }
}
