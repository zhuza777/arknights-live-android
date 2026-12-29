package com.arknightslive.android.capture

import java.nio.ByteBuffer

data class Ipv4Packet(
    val protocol: Int,
    val srcIp: ByteArray,
    val dstIp: ByteArray,
    val srcPort: Int,
    val dstPort: Int,
    val seqNum: Long,
    val ackNum: Long,
    val tcpFlags: Int,
    val windowSize: Int,
    val payload: ByteArray
) {
    val srcIpStr: String
        get() = "${srcIp[0].toInt() and 0xFF}.${srcIp[1].toInt() and 0xFF}.${srcIp[2].toInt() and 0xFF}.${srcIp[3].toInt() and 0xFF}"

    val dstIpStr: String
        get() = "${dstIp[0].toInt() and 0xFF}.${dstIp[1].toInt() and 0xFF}.${dstIp[2].toInt() and 0xFF}.${dstIp[3].toInt() and 0xFF}"

    companion object {
        const val PROTO_TCP = 6
        const val PROTO_UDP = 17

        const val TCP_FIN = 0x01
        const val TCP_SYN = 0x02
        const val TCP_RST = 0x04
        const val TCP_PSH = 0x08
        const val TCP_ACK = 0x10

        fun parse(raw: ByteArray, length: Int): Ipv4Packet? {
            if (length < 20) return null
            val version = (raw[0].toInt() ushr 4) and 0x0F
            if (version != 4) return null
            val ihl = (raw[0].toInt() and 0x0F) * 4
            if (ihl < 20 || length < ihl) return null

            val totalLen = ((raw[2].toInt() and 0xFF) shl 8) or (raw[3].toInt() and 0xFF)
            val pktLen = minOf(length, totalLen)
            val proto = raw[9].toInt() and 0xFF
            val srcIp = raw.copyOfRange(12, 16)
            val dstIp = raw.copyOfRange(16, 20)

            return when (proto) {
                PROTO_TCP -> {
                    if (pktLen < ihl + 20) return null
                    val srcPort = readU16(raw, ihl)
                    val dstPort = readU16(raw, ihl + 2)
                    val seqNum = readU32(raw, ihl + 4)
                    val ackNum = readU32(raw, ihl + 8)
                    val dataOffset = ((raw[ihl + 12].toInt() ushr 4) and 0x0F) * 4
                    if (dataOffset < 20 || pktLen < ihl + dataOffset) return null
                    val flags = raw[ihl + 13].toInt() and 0x3F
                    val window = readU16(raw, ihl + 14)
                    val payloadStart = ihl + dataOffset
                    val payload = if (pktLen > payloadStart) raw.copyOfRange(payloadStart, pktLen) else ByteArray(0)
                    Ipv4Packet(proto, srcIp, dstIp, srcPort, dstPort, seqNum, ackNum, flags, window, payload)
                }
                PROTO_UDP -> {
                    if (pktLen < ihl + 8) return null
                    val srcPort = readU16(raw, ihl)
                    val dstPort = readU16(raw, ihl + 2)
                    val udpLen = readU16(raw, ihl + 4)
                    val payloadEnd = minOf(pktLen, ihl + udpLen)
                    val payload = if (payloadEnd > ihl + 8) raw.copyOfRange(ihl + 8, payloadEnd) else ByteArray(0)
                    Ipv4Packet(proto, srcIp, dstIp, srcPort, dstPort, 0L, 0L, 0, 0, payload)
                }
                else -> null
            }
        }

        fun buildTcpPacket(
            srcIp: ByteArray,
            dstIp: ByteArray,
            srcPort: Int,
            dstPort: Int,
            seqNum: Long,
            ackNum: Long,
            flags: Int,
            windowSize: Int,
            payload: ByteArray,
            mssOption: Int? = null
        ): ByteArray {
            val tcpHeaderLen = if (mssOption != null) 24 else 20
            val totalLen = 20 + tcpHeaderLen + payload.size
            val buf = ByteBuffer.allocate(totalLen)

            // IPv4 Header
            buf.put(0x45.toByte())
            buf.put(0)
            buf.putShort(totalLen.toShort())
            buf.putShort(0) // ID
            buf.putShort(0x4000.toShort()) // DF
            buf.put(64.toByte()) // TTL
            buf.put(PROTO_TCP.toByte())
            buf.putShort(0) // IP checksum placeholder
            buf.put(srcIp, 0, 4)
            buf.put(dstIp, 0, 4)

            // TCP Header
            buf.putShort(srcPort.toShort())
            buf.putShort(dstPort.toShort())
            buf.putInt(seqNum.toInt())
            buf.putInt(ackNum.toInt())
            buf.put(((tcpHeaderLen / 4) shl 4).toByte())
            buf.put((flags and 0x3F).toByte())
            buf.putShort(windowSize.toShort())
            buf.putShort(0) // TCP checksum placeholder
            buf.putShort(0) // urgent ptr
            if (mssOption != null) {
                buf.put(2.toByte()) // Kind = MSS
                buf.put(4.toByte()) // Length = 4
                buf.putShort(mssOption.toShort())
            }
            buf.put(payload)

            val arr = buf.array()
            val ipSum = checksum(arr, 0, 20)
            arr[10] = ((ipSum ushr 8) and 0xFF).toByte()
            arr[11] = (ipSum and 0xFF).toByte()

            val tcpSum = transportChecksum(srcIp, dstIp, PROTO_TCP, arr, 20, tcpHeaderLen + payload.size)
            arr[36] = ((tcpSum ushr 8) and 0xFF).toByte()
            arr[37] = (tcpSum and 0xFF).toByte()
            return arr
        }

        fun buildUdpPacket(
            srcIp: ByteArray,
            dstIp: ByteArray,
            srcPort: Int,
            dstPort: Int,
            payload: ByteArray
        ): ByteArray {
            val udpLen = 8 + payload.size
            val totalLen = 20 + udpLen
            val buf = ByteBuffer.allocate(totalLen)

            buf.put(0x45.toByte())
            buf.put(0)
            buf.putShort(totalLen.toShort())
            buf.putShort(0)
            buf.putShort(0x4000.toShort())
            buf.put(64.toByte())
            buf.put(PROTO_UDP.toByte())
            buf.putShort(0)
            buf.put(srcIp, 0, 4)
            buf.put(dstIp, 0, 4)

            buf.putShort(srcPort.toShort())
            buf.putShort(dstPort.toShort())
            buf.putShort(udpLen.toShort())
            buf.putShort(0)
            buf.put(payload)

            val arr = buf.array()
            val ipSum = checksum(arr, 0, 20)
            arr[10] = ((ipSum ushr 8) and 0xFF).toByte()
            arr[11] = (ipSum and 0xFF).toByte()

            val udpSum = transportChecksum(srcIp, dstIp, PROTO_UDP, arr, 20, udpLen)
            arr[26] = ((udpSum ushr 8) and 0xFF).toByte()
            arr[27] = (udpSum and 0xFF).toByte()
            return arr
        }

        private fun readU16(arr: ByteArray, off: Int): Int {
            return ((arr[off].toInt() and 0xFF) shl 8) or (arr[off + 1].toInt() and 0xFF)
        }

        private fun readU32(arr: ByteArray, off: Int): Long {
            return (((arr[off].toLong() and 0xFF) shl 24) or
                ((arr[off + 1].toLong() and 0xFF) shl 16) or
                ((arr[off + 2].toLong() and 0xFF) shl 8) or
                (arr[off + 3].toLong() and 0xFF))
        }

        private fun checksum(data: ByteArray, offset: Int, length: Int): Int {
            var sum = 0L
            var i = offset
            val end = offset + length
            while (i + 1 < end) {
                val word = ((data[i].toInt() and 0xFF) shl 8) or (data[i + 1].toInt() and 0xFF)
                sum += word
                i += 2
            }
            if (i < end) {
                sum += (data[i].toInt() and 0xFF) shl 8
            }
            while ((sum ushr 16) != 0L) {
                sum = (sum and 0xFFFF) + (sum ushr 16)
            }
            return (sum.inv() and 0xFFFF).toInt()
        }

        private fun transportChecksum(
            srcIp: ByteArray,
            dstIp: ByteArray,
            proto: Int,
            data: ByteArray,
            offset: Int,
            length: Int
        ): Int {
            var sum = 0L
            sum += ((srcIp[0].toInt() and 0xFF) shl 8) or (srcIp[1].toInt() and 0xFF)
            sum += ((srcIp[2].toInt() and 0xFF) shl 8) or (srcIp[3].toInt() and 0xFF)
            sum += ((dstIp[0].toInt() and 0xFF) shl 8) or (dstIp[1].toInt() and 0xFF)
            sum += ((dstIp[2].toInt() and 0xFF) shl 8) or (dstIp[3].toInt() and 0xFF)
            sum += proto
            sum += length

            var i = offset
            val end = offset + length
            while (i + 1 < end) {
                sum += ((data[i].toInt() and 0xFF) shl 8) or (data[i + 1].toInt() and 0xFF)
                i += 2
            }
            if (i < end) {
                sum += (data[i].toInt() and 0xFF) shl 8
            }
            while ((sum ushr 16) != 0L) {
                sum = (sum and 0xFFFF) + (sum ushr 16)
            }
            return (sum.inv() and 0xFFFF).toInt()
        }
    }
}
