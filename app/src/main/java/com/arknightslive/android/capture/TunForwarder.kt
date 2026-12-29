package com.arknightslive.android.capture

import android.net.VpnService
import android.util.Log
import com.arknightslive.android.model.GamePackages
import java.io.FileOutputStream
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.Socket
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.ScheduledExecutorService
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong

/**
 * Userspace IPv4 TCP/UDP transparent forwarder over Android VpnService.protect().
 * Features per-session ordered uplink reassembly, downstream sliding-window flow control,
 * fast/RTO retransmission, MSS=1360 negotiation, and duplicate-SYN protection so HTTPS auth
 * and large game asset downloads work reliably across all Android OEMs and mobile networks.
 */
class TunForwarder(
    private val vpn: VpnService,
    private val tunOut: FileOutputStream,
    private val onFrame: (CapturedFrame) -> Unit
) {
    private val running = AtomicBoolean(true)
    private val pool: ExecutorService = Executors.newCachedThreadPool()
    private val rtoScheduler: ScheduledExecutorService = Executors.newSingleThreadScheduledExecutor()
    private val writeLock = Any()
    private val tcpSessions = ConcurrentHashMap<String, TcpSession>()
    private val udpSockets = ConcurrentHashMap<String, DatagramSocket>()
    private val frameCounter = AtomicLong(0)

    init {
        rtoScheduler.scheduleWithFixedDelay(
            {
                if (!running.get() || tcpSessions.isEmpty()) return@scheduleWithFixedDelay
                val now = System.currentTimeMillis()
                for (session in tcpSessions.values) {
                    if (session.hasUnackedData()) {
                        session.retransmitExpired(now)
                    }
                }
            },
            600L,
            600L,
            TimeUnit.MILLISECONDS
        )
    }

    private inner class TcpSession(
        val key: String,
        val clientIp: ByteArray,
        val clientPort: Int,
        val serverIp: ByteArray,
        val serverPort: Int,
        val initialClientSeq: Long
    ) {
        val tracked = GamePackages.isTrackedPort(serverPort)
        val c2sSlicer = if (tracked) FrameSlicer("c2s", serverPort) else null
        val s2cSlicer = if (tracked) FrameSlicer("s2c", serverPort) else null
        val assembler = TcpStreamAssembler((initialClientSeq + 1L) and 0xFFFFFFFFL)
        val initialServerSeq = (100_000L + (System.nanoTime() and 0xFFFFFF)) and 0xFFFFFFFFL
        val sendWindow = TcpSendWindow((initialServerSeq + 1L) and 0xFFFFFFFFL, maxWindowBytes = 32 * 1024)
        val windowLock = Object()
        val uplinkQueue = LinkedBlockingQueue<ByteArray>()
        @Volatile var synAckSent = false
        @Volatile var clientFinReceived = false
        @Volatile var socket: Socket? = null
        val closed = AtomicBoolean(false)

        fun sendSynAck() {
            val synAck = Ipv4Packet.buildTcpPacket(
                srcIp = serverIp,
                dstIp = clientIp,
                srcPort = serverPort,
                dstPort = clientPort,
                seqNum = initialServerSeq,
                ackNum = assembler.expectedSeq,
                flags = Ipv4Packet.TCP_SYN or Ipv4Packet.TCP_ACK,
                windowSize = 65535,
                payload = ByteArray(0),
                mssOption = 1360
            )
            writeTun(synAck)
        }

        fun start() {
            pool.execute {
                try {
                    val s = Socket()
                    vpn.protect(s)
                    s.tcpNoDelay = true
                    s.connect(InetSocketAddress(InetAddress.getByAddress(serverIp), serverPort), 12_000)
                    s.soTimeout = 0
                    socket = s
                    if (tracked) {
                        Log.i(TAG, "Connected tracked game flow: $key")
                    }

                    synAckSent = true
                    sendSynAck()

                    // Dedicated ordered uplink writer thread for this session
                    pool.execute { runUplinkWriter(s) }

                    // Downstream reader: server -> game client with sliding window backpressure
                    val input = s.getInputStream()
                    val buf = ByteArray(16384)
                    while (running.get() && !closed.get()) {
                        val n = input.read(buf)
                        if (n <= 0) break
                        val chunk = buf.copyOf(n)
                        if (s2cSlicer != null) {
                            val now = System.currentTimeMillis()
                            for (frame in s2cSlicer.feed(chunk, now)) {
                                val nFrame = frameCounter.incrementAndGet()
                                if (nFrame <= 15L || nFrame % 25L == 0L) {
                                    Log.i(TAG, "Frame #$nFrame s2c port=$serverPort msg=${frame.msg} len=${frame.payload.size}")
                                }
                                onFrame(frame)
                            }
                        }
                        var off = 0
                        while (off < chunk.size && running.get() && !closed.get()) {
                            val segLen = minOf(1360, chunk.size - off)
                            waitForSendWindow(segLen)
                            if (!running.get() || closed.get()) break
                            val seg = chunk.copyOfRange(off, off + segLen)
                            val seq = sendWindow.recordSent(seg, System.currentTimeMillis())
                            sendDataSegment(seq, seg)
                            off += segLen
                        }
                    }

                    // Drain unacked segments briefly before sending FIN
                    waitForDrain(1500L)
                    if (!closed.get()) {
                        val finSeq = sendWindow.advanceSeq(1L)
                        val fin = Ipv4Packet.buildTcpPacket(
                            srcIp = serverIp,
                            dstIp = clientIp,
                            srcPort = serverPort,
                            dstPort = clientPort,
                            seqNum = finSeq,
                            ackNum = assembler.expectedSeq,
                            flags = Ipv4Packet.TCP_FIN or Ipv4Packet.TCP_ACK,
                            windowSize = 65535,
                            payload = ByteArray(0)
                        )
                        writeTun(fin)
                    }
                } catch (e: Throwable) {
                    Log.w(TAG, "TCP session error $key: ${e.message}")
                    sendRst()
                } finally {
                    close()
                }
            }
        }

        private fun waitForSendWindow(segLen: Int) {
            synchronized(windowLock) {
                var waited = 0L
                while (running.get() && !closed.get() && !sendWindow.canSend(segLen) && waited < 4000L) {
                    runCatching { windowLock.wait(200L) }
                    waited += 200L
                }
            }
        }

        private fun waitForDrain(maxWaitMs: Long) {
            synchronized(windowLock) {
                val end = System.currentTimeMillis() + maxWaitMs
                while (running.get() && !closed.get() && sendWindow.inFlightBytes() > 0) {
                    val left = end - System.currentTimeMillis()
                    if (left <= 0L) break
                    runCatching { windowLock.wait(minOf(left, 200L)) }
                }
            }
        }

        private fun sendDataSegment(seq: Long, seg: ByteArray) {
            val pkt = Ipv4Packet.buildTcpPacket(
                srcIp = serverIp,
                dstIp = clientIp,
                srcPort = serverPort,
                dstPort = clientPort,
                seqNum = seq,
                ackNum = assembler.expectedSeq,
                flags = Ipv4Packet.TCP_ACK or Ipv4Packet.TCP_PSH,
                windowSize = 65535,
                payload = seg
            )
            writeTun(pkt)
        }

        fun hasUnackedData(): Boolean = !closed.get() && synAckSent && sendWindow.inFlightBytes() > 0

        fun retransmitExpired(nowMs: Long) {
            if (closed.get() || !synAckSent) return
            val expired = sendWindow.collectExpired(nowMs, rtoMs = 600L)
            for ((seq, payload) in expired) {
                sendDataSegment(seq, payload)
            }
        }

        private fun runUplinkWriter(s: Socket) {
            try {
                val out = s.getOutputStream()
                while (running.get() && !closed.get()) {
                    val data = uplinkQueue.poll(500, TimeUnit.MILLISECONDS)
                    if (data != null) {
                        if (data.isEmpty() && clientFinReceived) {
                            runCatching { s.shutdownOutput() }
                            break
                        }
                        if (data.isNotEmpty()) {
                            out.write(data)
                            out.flush()
                        }
                    } else if (clientFinReceived && uplinkQueue.isEmpty()) {
                        runCatching { s.shutdownOutput() }
                        break
                    }
                }
            } catch (_: Throwable) {
                if (!closed.get()) {
                    sendRst()
                    close()
                }
            }
        }

        fun onClientPacket(pkt: Ipv4Packet) {
            if (closed.get()) return
            if ((pkt.tcpFlags and Ipv4Packet.TCP_RST) != 0) {
                close()
                return
            }

            if ((pkt.tcpFlags and Ipv4Packet.TCP_ACK) != 0) {
                val fastRetrans = sendWindow.onAck(pkt.ackNum, pkt.windowSize)
                synchronized(windowLock) { windowLock.notifyAll() }
                if (fastRetrans != null) {
                    sendDataSegment(fastRetrans.first, fastRetrans.second)
                }
            }

            var needAck = false
            if (pkt.payload.isNotEmpty()) {
                needAck = true
                val ordered = assembler.onSegment(pkt.seqNum, pkt.payload)
                if (ordered.isNotEmpty()) {
                    if (c2sSlicer != null) {
                        val now = System.currentTimeMillis()
                        for (frame in c2sSlicer.feed(ordered, now)) {
                            val nFrame = frameCounter.incrementAndGet()
                            if (nFrame <= 15L || nFrame % 25L == 0L) {
                                Log.i(TAG, "Frame #$nFrame c2s port=$serverPort msg=${frame.msg} len=${frame.payload.size}")
                            }
                            onFrame(frame)
                        }
                    }
                    uplinkQueue.offer(ordered)
                }
            }

            if ((pkt.tcpFlags and Ipv4Packet.TCP_FIN) != 0) {
                clientFinReceived = true
                val finSeq = (pkt.seqNum + pkt.payload.size) and 0xFFFFFFFFL
                val ackForFin = if (finSeq == assembler.expectedSeq) (finSeq + 1L) and 0xFFFFFFFFL else assembler.expectedSeq
                uplinkQueue.offer(ByteArray(0))
                val finAck = Ipv4Packet.buildTcpPacket(
                    srcIp = serverIp,
                    dstIp = clientIp,
                    srcPort = serverPort,
                    dstPort = clientPort,
                    seqNum = sendWindow.currentNextSeq(),
                    ackNum = ackForFin,
                    flags = Ipv4Packet.TCP_ACK,
                    windowSize = 65535,
                    payload = ByteArray(0)
                )
                writeTun(finAck)
                return
            }

            if (needAck) {
                val ack = Ipv4Packet.buildTcpPacket(
                    srcIp = serverIp,
                    dstIp = clientIp,
                    srcPort = serverPort,
                    dstPort = clientPort,
                    seqNum = sendWindow.currentNextSeq(),
                    ackNum = assembler.expectedSeq,
                    flags = Ipv4Packet.TCP_ACK,
                    windowSize = 65535,
                    payload = ByteArray(0)
                )
                writeTun(ack)
            }
        }

        private fun sendRst() {
            if (!running.get()) return
            val rst = Ipv4Packet.buildTcpPacket(
                srcIp = serverIp,
                dstIp = clientIp,
                srcPort = serverPort,
                dstPort = clientPort,
                seqNum = sendWindow.currentNextSeq(),
                ackNum = assembler.expectedSeq,
                flags = Ipv4Packet.TCP_RST or Ipv4Packet.TCP_ACK,
                windowSize = 0,
                payload = ByteArray(0)
            )
            writeTun(rst)
        }

        fun close() {
            if (!closed.compareAndSet(false, true)) return
            tcpSessions.remove(key)
            synchronized(windowLock) { windowLock.notifyAll() }
            uplinkQueue.offer(ByteArray(0))
            runCatching { socket?.close() }
        }
    }

    fun handlePacket(raw: ByteArray, len: Int) {
        val pkt = Ipv4Packet.parse(raw, len) ?: return
        when (pkt.protocol) {
            Ipv4Packet.PROTO_TCP -> handleTcp(pkt)
            Ipv4Packet.PROTO_UDP -> handleUdp(pkt)
        }
    }

    private fun handleTcp(pkt: Ipv4Packet) {
        val key = "${pkt.srcIpStr}:${pkt.srcPort}->${pkt.dstIpStr}:${pkt.dstPort}"
        val isSyn = (pkt.tcpFlags and Ipv4Packet.TCP_SYN) != 0 && (pkt.tcpFlags and Ipv4Packet.TCP_ACK) == 0
        if (isSyn) {
            val existing = tcpSessions[key]
            if (existing != null && !existing.closed.get() && existing.initialClientSeq == pkt.seqNum) {
                // Retransmitted SYN for an in-flight/connected session: never kill it!
                if (existing.synAckSent) {
                    existing.sendSynAck()
                }
                return
            }
            tcpSessions.remove(key)?.close()
            val session = TcpSession(key, pkt.srcIp, pkt.srcPort, pkt.dstIp, pkt.dstPort, pkt.seqNum)
            tcpSessions[key] = session
            session.start()
            return
        }
        tcpSessions[key]?.onClientPacket(pkt)
    }

    private fun handleUdp(pkt: Ipv4Packet) {
        // Drop QUIC/HTTP3 (UDP 443) so mobile HTTP clients cleanly fall back to TCP HTTPS 443
        if (pkt.dstPort == 443) return

        val key = "${pkt.srcIpStr}:${pkt.srcPort}->${pkt.dstIpStr}:${pkt.dstPort}"
        val existing = udpSockets[key]
        if (existing != null) {
            pool.execute {
                runCatching {
                    val dstAddr = InetAddress.getByAddress(pkt.dstIp)
                    existing.send(DatagramPacket(pkt.payload, pkt.payload.size, dstAddr, pkt.dstPort))
                }
            }
            return
        }
        pool.execute {
            try {
                val ds = DatagramSocket()
                vpn.protect(ds)
                ds.soTimeout = 15_000
                udpSockets[key] = ds
                val dstAddr = InetAddress.getByAddress(pkt.dstIp)
                ds.send(DatagramPacket(pkt.payload, pkt.payload.size, dstAddr, pkt.dstPort))
                val recvBuf = ByteArray(4096)
                while (running.get() && !ds.isClosed) {
                    val resp = DatagramPacket(recvBuf, recvBuf.size)
                    ds.receive(resp)
                    val out = Ipv4Packet.buildUdpPacket(
                        srcIp = pkt.dstIp,
                        dstIp = pkt.srcIp,
                        srcPort = pkt.dstPort,
                        dstPort = pkt.srcPort,
                        payload = recvBuf.copyOf(resp.length)
                    )
                    writeTun(out)
                }
            } catch (_: Throwable) {
                // timeout or closed
            } finally {
                udpSockets.remove(key)?.close()
            }
        }
    }

    private fun writeTun(packet: ByteArray) {
        if (!running.get()) return
        synchronized(writeLock) {
            runCatching { tunOut.write(packet) }
        }
    }

    fun shutdown() {
        if (!running.compareAndSet(true, false)) return
        rtoScheduler.shutdownNow()
        tcpSessions.values.toList().forEach { it.close() }
        udpSockets.values.toList().forEach { runCatching { it.close() } }
        udpSockets.clear()
        pool.shutdownNow()
    }

    companion object {
        private const val TAG = "ArknightsVpn"
    }
}
