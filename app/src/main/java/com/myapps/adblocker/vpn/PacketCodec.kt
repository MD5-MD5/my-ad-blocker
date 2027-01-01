package com.myapps.adblocker.vpn

import java.net.InetAddress

/**
 * Pure-Kotlin IPv4/IPv6 + UDP packet parser and response builder, plus TCP RST responder.
 * Avoids native dependencies and ensures valid IP/UDP/TCP checksums on Android TUN interfaces.
 */
object PacketCodec {

    const val PROTO_TCP = 6
    const val PROTO_UDP = 17

    data class UdpPacket(
        val ipVersion: Int,
        val srcIp: ByteArray,
        val dstIp: ByteArray,
        val srcPort: Int,
        val dstPort: Int,
        val payload: ByteArray,
        val payloadOffset: Int,
        val payloadLength: Int
    ) {
        fun copyPayload(): ByteArray = payload.copyOfRange(payloadOffset, payloadOffset + payloadLength)
    }

    sealed class ParsedPacket {
        data class Udp(val packet: UdpPacket) : ParsedPacket()
        data class Tcp(
            val ipVersion: Int,
            val srcIp: ByteArray,
            val dstIp: ByteArray,
            val srcPort: Int,
            val dstPort: Int,
            val seqNum: Long,
            val ackNum: Long,
            val flags: Int
        ) : ParsedPacket()

        data object Ignored : ParsedPacket()
    }

    fun parse(buffer: ByteArray, length: Int): ParsedPacket {
        if (length < 20) return ParsedPacket.Ignored
        val version = (buffer[0].toInt() ushr 4) and 0x0F
        return when (version) {
            4 -> parseIpv4(buffer, length)
            6 -> parseIpv6(buffer, length)
            else -> ParsedPacket.Ignored
        }
    }

    private fun parseIpv4(buffer: ByteArray, length: Int): ParsedPacket {
        val ihl = (buffer[0].toInt() and 0x0F) * 4
        if (ihl < 20 || length < ihl) return ParsedPacket.Ignored

        val totalLength = readU16(buffer, 2).coerceAtMost(length)
        if (totalLength < ihl) return ParsedPacket.Ignored

        val protocol = buffer[9].toInt() and 0xFF
        val srcIp = buffer.copyOfRange(12, 16)
        val dstIp = buffer.copyOfRange(16, 20)

        return parseTransport(4, srcIp, dstIp, buffer, ihl, totalLength, protocol)
    }

    private fun parseIpv6(buffer: ByteArray, length: Int): ParsedPacket {
        if (length < 40) return ParsedPacket.Ignored
        val payloadLen = readU16(buffer, 4)
        val totalLength = (40 + payloadLen).coerceAtMost(length)
        var nextHeader = buffer[6].toInt() and 0xFF
        val srcIp = buffer.copyOfRange(8, 24)
        val dstIp = buffer.copyOfRange(24, 40)
        var offset = 40

        // Skip common IPv6 extension headers safely
        var extCount = 0
        while (extCount < 6 && offset + 8 <= totalLength &&
            (nextHeader == 0 || nextHeader == 43 || nextHeader == 60)
        ) {
            val newNext = buffer[offset].toInt() and 0xFF
            val extLen = ((buffer[offset + 1].toInt() and 0xFF) + 1) * 8
            offset += extLen
            nextHeader = newNext
            extCount++
        }

        if (offset > totalLength) return ParsedPacket.Ignored
        return parseTransport(6, srcIp, dstIp, buffer, offset, totalLength, nextHeader)
    }

    private fun parseTransport(
        ipVersion: Int,
        srcIp: ByteArray,
        dstIp: ByteArray,
        buffer: ByteArray,
        offset: Int,
        totalLength: Int,
        protocol: Int
    ): ParsedPacket {
        return when (protocol) {
            PROTO_UDP -> {
                if (totalLength < offset + 8) return ParsedPacket.Ignored
                val srcPort = readU16(buffer, offset)
                val dstPort = readU16(buffer, offset + 2)
                val udpLen = readU16(buffer, offset + 4)
                val dataLen = (udpLen - 8).coerceAtLeast(0)
                val dataOffset = offset + 8
                if (dataOffset + dataLen > totalLength) return ParsedPacket.Ignored
                ParsedPacket.Udp(
                    UdpPacket(
                        ipVersion = ipVersion,
                        srcIp = srcIp,
                        dstIp = dstIp,
                        srcPort = srcPort,
                        dstPort = dstPort,
                        payload = buffer,
                        payloadOffset = dataOffset,
                        payloadLength = dataLen
                    )
                )
            }
            PROTO_TCP -> {
                if (totalLength < offset + 20) return ParsedPacket.Ignored
                val srcPort = readU16(buffer, offset)
                val dstPort = readU16(buffer, offset + 2)
                val seqNum = readU32(buffer, offset + 4)
                val ackNum = readU32(buffer, offset + 8)
                val flags = buffer[offset + 13].toInt() and 0xFF
                ParsedPacket.Tcp(
                    ipVersion = ipVersion,
                    srcIp = srcIp,
                    dstIp = dstIp,
                    srcPort = srcPort,
                    dstPort = dstPort,
                    seqNum = seqNum,
                    ackNum = ackNum,
                    flags = flags
                )
            }
            else -> ParsedPacket.Ignored
        }
    }

    fun buildUdpResponse(request: UdpPacket, dnsResponse: ByteArray): ByteArray {
        return if (request.ipVersion == 4) {
            buildIpv4Udp(
                srcIp = request.dstIp,
                dstIp = request.srcIp,
                srcPort = request.dstPort,
                dstPort = request.srcPort,
                payload = dnsResponse
            )
        } else {
            buildIpv6Udp(
                srcIp = request.dstIp,
                dstIp = request.srcIp,
                srcPort = request.dstPort,
                dstPort = request.srcPort,
                payload = dnsResponse
            )
        }
    }

    fun buildIpv4Udp(
        srcIp: ByteArray,
        dstIp: ByteArray,
        srcPort: Int,
        dstPort: Int,
        payload: ByteArray
    ): ByteArray {
        val udpLen = 8 + payload.size
        val totalLen = 20 + udpLen
        val out = ByteArray(totalLen)

        // IPv4 header
        out[0] = 0x45.toByte()
        out[1] = 0
        writeU16(out, 2, totalLen)
        writeU16(out, 4, 0)
        writeU16(out, 6, 0x4000) // Don't Fragment
        out[8] = 64 // TTL
        out[9] = PROTO_UDP.toByte()
        writeU16(out, 10, 0)
        System.arraycopy(srcIp, 0, out, 12, 4)
        System.arraycopy(dstIp, 0, out, 16, 4)
        writeU16(out, 10, internetChecksum(out, 0, 20))

        // UDP header
        writeU16(out, 20, srcPort)
        writeU16(out, 22, dstPort)
        writeU16(out, 24, udpLen)
        writeU16(out, 26, 0)
        System.arraycopy(payload, 0, out, 28, payload.size)

        val udpChecksum = ipv4PseudoChecksum(srcIp, dstIp, PROTO_UDP, out, 20, udpLen)
        writeU16(out, 26, if (udpChecksum == 0) 0xFFFF else udpChecksum)
        return out
    }

    fun buildIpv6Udp(
        srcIp: ByteArray,
        dstIp: ByteArray,
        srcPort: Int,
        dstPort: Int,
        payload: ByteArray
    ): ByteArray {
        val udpLen = 8 + payload.size
        val totalLen = 40 + udpLen
        val out = ByteArray(totalLen)

        // IPv6 header
        out[0] = 0x60.toByte()
        writeU16(out, 4, udpLen)
        out[6] = PROTO_UDP.toByte()
        out[7] = 64 // Hop limit
        System.arraycopy(srcIp, 0, out, 8, 16)
        System.arraycopy(dstIp, 0, out, 24, 16)

        // UDP header
        writeU16(out, 40, srcPort)
        writeU16(out, 42, dstPort)
        writeU16(out, 44, udpLen)
        writeU16(out, 46, 0)
        System.arraycopy(payload, 0, out, 48, payload.size)

        val udpChecksum = ipv6PseudoChecksum(srcIp, dstIp, PROTO_UDP, out, 40, udpLen)
        writeU16(out, 46, if (udpChecksum == 0) 0xFFFF else udpChecksum)
        return out
    }

    /**
     * Builds a TCP RST+ACK (or RST) packet so any DNS-over-TCP connection to the virtual DNS IP
     * fails immediately and falls back to UDP instead of hanging for seconds.
     */
    fun buildTcpResetResponse(tcp: ParsedPacket.Tcp): ByteArray? {
        // Never reply to an existing RST packet to avoid RST loops
        if ((tcp.flags and 0x04) != 0) return null

        val tcpHeader = ByteArray(20)
        val isSyn = (tcp.flags and 0x02) != 0
        val outSeq = if ((tcp.flags and 0x10) != 0) tcp.ackNum else 0L
        val outAck = if (isSyn) (tcp.seqNum + 1L) and 0xFFFFFFFFL else tcp.seqNum
        val outFlags = if (isSyn) 0x14 else 0x04 // RST+ACK for SYN, else RST

        writeU16(tcpHeader, 0, tcp.dstPort)
        writeU16(tcpHeader, 2, tcp.srcPort)
        writeU32(tcpHeader, 4, outSeq)
        writeU32(tcpHeader, 8, if ((outFlags and 0x10) != 0) outAck else 0L)
        tcpHeader[12] = 0x50.toByte() // data offset = 5 (20 bytes)
        tcpHeader[13] = outFlags.toByte()
        writeU16(tcpHeader, 14, 0) // window = 0
        writeU16(tcpHeader, 16, 0) // checksum placeholder
        writeU16(tcpHeader, 18, 0) // urgent pointer = 0

        return if (tcp.ipVersion == 4) {
            val totalLen = 20 + 20
            val out = ByteArray(totalLen)
            out[0] = 0x45.toByte()
            writeU16(out, 2, totalLen)
            writeU16(out, 6, 0x4000)
            out[8] = 64
            out[9] = PROTO_TCP.toByte()
            System.arraycopy(tcp.dstIp, 0, out, 12, 4)
            System.arraycopy(tcp.srcIp, 0, out, 16, 4)
            writeU16(out, 10, internetChecksum(out, 0, 20))
            System.arraycopy(tcpHeader, 0, out, 20, 20)
            val tcpCsum = ipv4PseudoChecksum(tcp.dstIp, tcp.srcIp, PROTO_TCP, out, 20, 20)
            writeU16(out, 36, tcpCsum)
            out
        } else {
            val totalLen = 40 + 20
            val out = ByteArray(totalLen)
            out[0] = 0x60.toByte()
            writeU16(out, 4, 20)
            out[6] = PROTO_TCP.toByte()
            out[7] = 64
            System.arraycopy(tcp.dstIp, 0, out, 8, 16)
            System.arraycopy(tcp.srcIp, 0, out, 24, 16)
            System.arraycopy(tcpHeader, 0, out, 40, 20)
            val tcpCsum = ipv6PseudoChecksum(tcp.dstIp, tcp.srcIp, PROTO_TCP, out, 40, 20)
            writeU16(out, 56, tcpCsum)
            out
        }
    }

    fun formatIp(bytes: ByteArray): String =
        runCatching { InetAddress.getByAddress(bytes).hostAddress ?: "" }.getOrDefault("")

    fun internetChecksum(data: ByteArray, offset: Int, length: Int): Int {
        var sum = 0L
        var i = offset
        val end = offset + length
        while (i + 1 < end) {
            sum += readU16(data, i)
            i += 2
        }
        if (i < end) {
            sum += (data[i].toInt() and 0xFF) shl 8
        }
        return foldChecksum(sum)
    }

    private fun ipv4PseudoChecksum(
        srcIp: ByteArray,
        dstIp: ByteArray,
        protocol: Int,
        transport: ByteArray,
        offset: Int,
        length: Int
    ): Int {
        var sum = 0L
        sum += readU16(srcIp, 0)
        sum += readU16(srcIp, 2)
        sum += readU16(dstIp, 0)
        sum += readU16(dstIp, 2)
        sum += protocol and 0xFF
        sum += length and 0xFFFF
        sum += rawSum(transport, offset, length)
        return foldChecksum(sum)
    }

    private fun ipv6PseudoChecksum(
        srcIp: ByteArray,
        dstIp: ByteArray,
        protocol: Int,
        transport: ByteArray,
        offset: Int,
        length: Int
    ): Int {
        var sum = 0L
        var i = 0
        while (i < 16) {
            sum += readU16(srcIp, i)
            sum += readU16(dstIp, i)
            i += 2
        }
        sum += (length ushr 16) and 0xFFFF
        sum += length and 0xFFFF
        sum += protocol and 0xFF
        sum += rawSum(transport, offset, length)
        return foldChecksum(sum)
    }

    private fun rawSum(data: ByteArray, offset: Int, length: Int): Long {
        var sum = 0L
        var i = offset
        val end = offset + length
        while (i + 1 < end) {
            sum += readU16(data, i)
            i += 2
        }
        if (i < end) {
            sum += (data[i].toInt() and 0xFF) shl 8
        }
        return sum
    }

    private fun foldChecksum(initial: Long): Int {
        var sum = initial
        while ((sum ushr 16) != 0L) {
            sum = (sum and 0xFFFFL) + (sum ushr 16)
        }
        return (sum.inv() and 0xFFFFL).toInt()
    }

    fun readU16(data: ByteArray, offset: Int): Int =
        ((data[offset].toInt() and 0xFF) shl 8) or (data[offset + 1].toInt() and 0xFF)

    fun readU32(data: ByteArray, offset: Int): Long =
        ((data[offset].toLong() and 0xFFL) shl 24) or
            ((data[offset + 1].toLong() and 0xFFL) shl 16) or
            ((data[offset + 2].toLong() and 0xFFL) shl 8) or
            (data[offset + 3].toLong() and 0xFFL)

    fun writeU16(data: ByteArray, offset: Int, value: Int) {
        data[offset] = ((value ushr 8) and 0xFF).toByte()
        data[offset + 1] = (value and 0xFF).toByte()
    }

    fun writeU32(data: ByteArray, offset: Int, value: Long) {
        data[offset] = ((value ushr 24) and 0xFF).toByte()
        data[offset + 1] = ((value ushr 16) and 0xFF).toByte()
        data[offset + 2] = ((value ushr 8) and 0xFF).toByte()
        data[offset + 3] = (value and 0xFF).toByte()
    }
}
