package com.arknightslive.android.capture

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Test

class Ipv4PacketTest {

    @Test
    fun buildsAndParsesTcpPacketRoundTrip() {
        val srcIp = byteArrayOf(10, 0, 0, 2)
        val dstIp = byteArrayOf(47, 100, 10, 20)
        val payload = byteArrayOf(0x00, 0x00, 0x00, 0x02, 0x00, 0x00, 0x01, 0x32, 0x11, 0x22)

        val raw = Ipv4Packet.buildTcpPacket(
            srcIp = srcIp,
            dstIp = dstIp,
            srcPort = 51234,
            dstPort = 6101,
            seqNum = 1000L,
            ackNum = 2000L,
            flags = Ipv4Packet.TCP_ACK or Ipv4Packet.TCP_PSH,
            windowSize = 65535,
            payload = payload
        )

        val parsed = Ipv4Packet.parse(raw, raw.size)
        assertNotNull(parsed)
        assertEquals(Ipv4Packet.PROTO_TCP, parsed!!.protocol)
        assertEquals("10.0.0.2", parsed.srcIpStr)
        assertEquals("47.100.10.20", parsed.dstIpStr)
        assertEquals(51234, parsed.srcPort)
        assertEquals(6101, parsed.dstPort)
        assertEquals(1000L, parsed.seqNum)
        assertEquals(2000L, parsed.ackNum)
        assertEquals(Ipv4Packet.TCP_ACK or Ipv4Packet.TCP_PSH, parsed.tcpFlags)
        assertArrayEquals(payload, parsed.payload)
    }

    @Test
    fun buildsAndParsesUdpPacketRoundTrip() {
        val srcIp = byteArrayOf(10, 0, 0, 2)
        val dstIp = byteArrayOf(8, 8, 8, 8)
        val dnsQuery = byteArrayOf(0x12, 0x34, 0x01, 0x00)

        val raw = Ipv4Packet.buildUdpPacket(
            srcIp = srcIp,
            dstIp = dstIp,
            srcPort = 40001,
            dstPort = 53,
            payload = dnsQuery
        )

        val parsed = Ipv4Packet.parse(raw, raw.size)
        assertNotNull(parsed)
        assertEquals(Ipv4Packet.PROTO_UDP, parsed!!.protocol)
        assertEquals(40001, parsed.srcPort)
        assertEquals(53, parsed.dstPort)
        assertArrayEquals(dnsQuery, parsed.payload)
    }
}
