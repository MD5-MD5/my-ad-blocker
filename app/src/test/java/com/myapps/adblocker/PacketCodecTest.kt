package com.myapps.adblocker

import com.myapps.adblocker.vpn.PacketCodec
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.net.InetAddress

class PacketCodecTest {

    @Test
    fun `roundtrips IPv4 UDP packet with valid header checksum`() {
        val src = byteArrayOf(10, 215.toByte(), 215.toByte(), 1)
        val dst = byteArrayOf(10, 215.toByte(), 215.toByte(), 2)
        val payload = byteArrayOf(1, 2, 3, 4, 5, 6, 7, 8, 9, 10, 11, 12)

        val pkt = PacketCodec.buildIpv4Udp(src, dst, 54321, 53, payload)
        // IPv4 header checksum over header including checksum field must equal 0
        assertEquals(0, PacketCodec.internetChecksum(pkt, 0, 20))

        val parsed = PacketCodec.parse(pkt, pkt.size)
        assertTrue(parsed is PacketCodec.ParsedPacket.Udp)
        val udp = (parsed as PacketCodec.ParsedPacket.Udp).packet
        assertEquals(4, udp.ipVersion)
        assertArrayEquals(src, udp.srcIp)
        assertArrayEquals(dst, udp.dstIp)
        assertEquals(54321, udp.srcPort)
        assertEquals(53, udp.dstPort)
        assertArrayEquals(payload, udp.copyPayload())
    }

    @Test
    fun `roundtrips IPv6 UDP packet`() {
        val src = InetAddress.getByName("fd00:1:fd00:1::1").address
        val dst = InetAddress.getByName("fd00:1:fd00:1::2").address
        val payload = byteArrayOf(10, 20, 30, 40)

        val pkt = PacketCodec.buildIpv6Udp(src, dst, 40000, 53, payload)
        val parsed = PacketCodec.parse(pkt, pkt.size)
        assertTrue(parsed is PacketCodec.ParsedPacket.Udp)
        val udp = (parsed as PacketCodec.ParsedPacket.Udp).packet
        assertEquals(6, udp.ipVersion)
        assertArrayEquals(src, udp.srcIp)
        assertArrayEquals(dst, udp.dstIp)
        assertArrayEquals(payload, udp.copyPayload())
    }

    @Test
    fun `builds TCP RST+ACK for SYN and ignores RST`() {
        val syn = PacketCodec.ParsedPacket.Tcp(
            ipVersion = 4,
            srcIp = byteArrayOf(10, 215.toByte(), 215.toByte(), 1),
            dstIp = byteArrayOf(10, 215.toByte(), 215.toByte(), 2),
            srcPort = 51000,
            dstPort = 53,
            seqNum = 100L,
            ackNum = 0L,
            flags = 0x02 // SYN
        )
        val rst = PacketCodec.buildTcpResetResponse(syn)
        assertNotNull(rst)
        assertEquals(0, PacketCodec.internetChecksum(rst!!, 0, 20))
        assertEquals(0x14, rst[33].toInt() and 0xFF) // RST + ACK
        assertEquals(101L, PacketCodec.readU32(rst, 28)) // ack = seq + 1

        val alreadyRst = syn.copy(flags = 0x04)
        assertNull(PacketCodec.buildTcpResetResponse(alreadyRst))
    }
}
