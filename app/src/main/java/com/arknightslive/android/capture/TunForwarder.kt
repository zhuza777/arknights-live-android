package com.arknightslive.android.capture

import android.net.VpnService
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
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong

/**
 * Lightweight userspace IPv4 TCP/UDP transparent forwarder over Android VpnService.protect().
 * All packets are forwarded unmodified; TCP traffic on ports 6000-6009 and 6100-6109 is passively
 * mirrored into FrameSlicer and emitted via [onFrame].
 */
class TunForwarder(
    private val vpn: VpnService,
    private val tunOut: FileOutputStream,
    private val onFrame: (CapturedFrame) -> Unit
) {
    private val running = AtomicBoolean(true)
    private val pool: ExecutorService = Executors.newCachedThreadPool()
    private val writeLock = Any()
    private val tcpSessions = ConcurrentHashMap<String, TcpSession>()
    private val udpSockets = ConcurrentHashMap<String, DatagramSocket>()

    private inner class TcpSession(
        val key: String,
        val clientIp: ByteArray,
        val clientPort: Int,
        val serverIp: ByteArray,
        val serverPort: Int,
        initialClientSeq: Long
    ) {
        val tracked = GamePackages.isTrackedPort(serverPort)
        val c2sSlicer = if (tracked) FrameSlicer("c2s", serverPort) else null
        val s2cSlicer = if (tracked) FrameSlicer("s2c", serverPort) else null
        val serverSeq = AtomicLong(100_000L + (System.nanoTime() and 0xFFFF))
        val clientExpectedSeq = AtomicLong((initialClientSeq + 1L) and 0xFFFFFFFFL)
        @Volatile var socket: Socket? = null
        val closed = AtomicBoolean(false)

        fun start() {
            pool.execute {
                try {
                    val s = Socket()
                    vpn.protect(s)
                    s.tcpNoDelay = true
                    s.connect(InetSocketAddress(InetAddress.getByAddress(serverIp), serverPort), 8000)
                    socket = s

                    // Send SYN-ACK back to game client
                    val synAck = Ipv4Packet.buildTcpPacket(
                        srcIp = serverIp,
                        dstIp = clientIp,
                        srcPort = serverPort,
                        dstPort = clientPort,
                        seqNum = serverSeq.getAndIncrement() and 0xFFFFFFFFL,
                        ackNum = clientExpectedSeq.get(),
                        flags = Ipv4Packet.TCP_SYN or Ipv4Packet.TCP_ACK,
                        windowSize = 65535,
                        payload = ByteArray(0)
                    )
                    writeTun(synAck)

                    // Downstream reader: server -> game client
                    val input = s.getInputStream()
                    val buf = ByteArray(16384)
                    while (running.get() && !closed.get()) {
                        val n = input.read(buf)
                        if (n <= 0) break
                        val chunk = buf.copyOf(n)
                        if (s2cSlicer != null) {
                            val now = System.currentTimeMillis()
                            for (frame in s2cSlicer.feed(chunk, now)) {
                                onFrame(frame)
                            }
                        }
                        var off = 0
                        while (off < chunk.size) {
                            val segLen = minOf(1360, chunk.size - off)
                            val seg = chunk.copyOfRange(off, off + segLen)
                            val seq = serverSeq.getAndAdd(segLen.toLong()) and 0xFFFFFFFFL
                            val pkt = Ipv4Packet.buildTcpPacket(
                                srcIp = serverIp,
                                dstIp = clientIp,
                                srcPort = serverPort,
                                dstPort = clientPort,
                                seqNum = seq,
                                ackNum = clientExpectedSeq.get(),
                                flags = Ipv4Packet.TCP_ACK or Ipv4Packet.TCP_PSH,
                                windowSize = 65535,
                                payload = seg
                            )
                            writeTun(pkt)
                            off += segLen
                        }
                    }

                    // Send FIN-ACK on remote close
                    if (!closed.get()) {
                        val fin = Ipv4Packet.buildTcpPacket(
                            srcIp = serverIp,
                            dstIp = clientIp,
                            srcPort = serverPort,
                            dstPort = clientPort,
                            seqNum = serverSeq.getAndIncrement() and 0xFFFFFFFFL,
                            ackNum = clientExpectedSeq.get(),
                            flags = Ipv4Packet.TCP_FIN or Ipv4Packet.TCP_ACK,
                            windowSize = 65535,
                            payload = ByteArray(0)
                        )
                        writeTun(fin)
                    }
                } catch (_: Throwable) {
                    sendRst()
                } finally {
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
            if (pkt.payload.isNotEmpty()) {
                val expected = clientExpectedSeq.get()
                if (pkt.seqNum == expected) {
                    clientExpectedSeq.set((expected + pkt.payload.size) and 0xFFFFFFFFL)
                    if (c2sSlicer != null) {
                        val now = System.currentTimeMillis()
                        for (frame in c2sSlicer.feed(pkt.payload, now)) {
                            onFrame(frame)
                        }
                    }
                    pool.execute {
                        try {
                            socket?.getOutputStream()?.write(pkt.payload)
                            socket?.getOutputStream()?.flush()
                        } catch (_: Throwable) {
                            sendRst()
                            close()
                        }
                    }
                }
                val ack = Ipv4Packet.buildTcpPacket(
                    srcIp = serverIp,
                    dstIp = clientIp,
                    srcPort = serverPort,
                    dstPort = clientPort,
                    seqNum = serverSeq.get() and 0xFFFFFFFFL,
                    ackNum = clientExpectedSeq.get(),
                    flags = Ipv4Packet.TCP_ACK,
                    windowSize = 65535,
                    payload = ByteArray(0)
                )
                writeTun(ack)
            }
            if ((pkt.tcpFlags and Ipv4Packet.TCP_FIN) != 0) {
                clientExpectedSeq.set((clientExpectedSeq.get() + 1L) and 0xFFFFFFFFL)
                val finAck = Ipv4Packet.buildTcpPacket(
                    srcIp = serverIp,
                    dstIp = clientIp,
                    srcPort = serverPort,
                    dstPort = clientPort,
                    seqNum = serverSeq.get() and 0xFFFFFFFFL,
                    ackNum = clientExpectedSeq.get(),
                    flags = Ipv4Packet.TCP_ACK,
                    windowSize = 65535,
                    payload = ByteArray(0)
                )
                writeTun(finAck)
                close()
            }
        }

        private fun sendRst() {
            if (!running.get()) return
            val rst = Ipv4Packet.buildTcpPacket(
                srcIp = serverIp,
                dstIp = clientIp,
                srcPort = serverPort,
                dstPort = clientPort,
                seqNum = serverSeq.get() and 0xFFFFFFFFL,
                ackNum = clientExpectedSeq.get(),
                flags = Ipv4Packet.TCP_RST or Ipv4Packet.TCP_ACK,
                windowSize = 0,
                payload = ByteArray(0)
            )
            writeTun(rst)
        }

        fun close() {
            if (!closed.compareAndSet(false, true)) return
            tcpSessions.remove(key)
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
            tcpSessions.remove(key)?.close()
            val session = TcpSession(key, pkt.srcIp, pkt.srcPort, pkt.dstIp, pkt.dstPort, pkt.seqNum)
            tcpSessions[key] = session
            session.start()
            return
        }
        tcpSessions[key]?.onClientPacket(pkt)
    }

    private fun handleUdp(pkt: Ipv4Packet) {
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
        if (!running.compareAndSet(false, true)) return
        tcpSessions.values.toList().forEach { it.close() }
        udpSockets.values.toList().forEach { runCatching { it.close() } }
        udpSockets.clear()
        pool.shutdownNow()
    }
}
