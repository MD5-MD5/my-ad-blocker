package com.myapps.adblocker.vpn

import java.io.ByteArrayOutputStream
import java.util.Locale

/**
 * Pure-Kotlin DNS wire-format parser and response generator.
 * Safely handles label compression with loop protection and builds
 * 0.0.0.0/:: or NXDOMAIN answers for blocked ad queries.
 */
object DnsCodec {

    const val TYPE_A = 1
    const val TYPE_AAAA = 28
    const val TYPE_HTTPS = 65
    const val TYPE_SVCB = 64

    const val RCODE_NOERROR = 0
    const val RCODE_NXDOMAIN = 3
    const val RCODE_SERVFAIL = 2

    enum class BlockMode {
        UNSPECIFIED_IP,
        NXDOMAIN
    }

    data class DnsQuestion(
        val transactionId: Int,
        val flags: Int,
        val domain: String,
        val qType: Int,
        val qClass: Int,
        val questionEndOffset: Int
    ) {
        val typeLabel: String
            get() = when (qType) {
                TYPE_A -> "A"
                TYPE_AAAA -> "AAAA"
                TYPE_HTTPS -> "HTTPS"
                TYPE_SVCB -> "SVCB"
                5 -> "CNAME"
                16 -> "TXT"
                else -> "T$qType"
            }
    }

    fun parseQuestion(packet: ByteArray, offset: Int = 0, length: Int = packet.size - offset): DnsQuestion? {
        if (length < 12) return null
        val end = offset + length
        val txId = PacketCodec.readU16(packet, offset)
        val flags = PacketCodec.readU16(packet, offset + 2)
        val qr = (flags ushr 15) and 1
        if (qr != 0) return null // Not a query
        val qdCount = PacketCodec.readU16(packet, offset + 4)
        if (qdCount < 1) return null

        val nameResult = readDomainName(packet, offset, end, offset + 12) ?: return null
        val afterName = nameResult.nextOffset
        if (afterName + 4 > end) return null

        val qType = PacketCodec.readU16(packet, afterName)
        val qClass = PacketCodec.readU16(packet, afterName + 2)
        val normalizedDomain = nameResult.name.trimEnd('.').lowercase(Locale.ROOT)
        if (normalizedDomain.isEmpty()) return null

        return DnsQuestion(
            transactionId = txId,
            flags = flags,
            domain = normalizedDomain,
            qType = qType,
            qClass = qClass,
            questionEndOffset = afterName + 4
        )
    }

    /**
     * Builds a blocked DNS response preserving the original question section.
     */
    fun buildBlockedResponse(
        request: ByteArray,
        reqOffset: Int,
        question: DnsQuestion,
        mode: BlockMode,
        ttlSeconds: Int = 300
    ): ByteArray {
        val rdBit = question.flags and 0x0100
        val questionBytesLen = question.questionEndOffset - (reqOffset + 12)
        if (questionBytesLen <= 0 || reqOffset + 12 + questionBytesLen > request.size) {
            return buildErrorResponse(question.transactionId, question.flags, RCODE_NXDOMAIN)
        }

        val out = ByteArrayOutputStream(questionBytesLen + 32)
        // Header (12 bytes)
        writeU16(out, question.transactionId)

        if (mode == BlockMode.NXDOMAIN) {
            val respFlags = 0x8000 or rdBit or 0x0080 or RCODE_NXDOMAIN // QR=1, RD, RA=1, NXDOMAIN
            writeU16(out, respFlags)
            writeU16(out, 1) // QDCOUNT
            writeU16(out, 0) // ANCOUNT
            writeU16(out, 0) // NSCOUNT
            writeU16(out, 0) // ARCOUNT
            out.write(request, reqOffset + 12, questionBytesLen)
            return out.toByteArray()
        }

        // UNSPECIFIED_IP mode: 0.0.0.0 for A, :: for AAAA, empty NOERROR for HTTPS/SVCB/others
        val respFlags = 0x8000 or rdBit or 0x0080 or RCODE_NOERROR
        val includeAnswer = question.qType == TYPE_A || question.qType == TYPE_AAAA
        writeU16(out, respFlags)
        writeU16(out, 1) // QDCOUNT
        writeU16(out, if (includeAnswer) 1 else 0) // ANCOUNT
        writeU16(out, 0) // NSCOUNT
        writeU16(out, 0) // ARCOUNT
        out.write(request, reqOffset + 12, questionBytesLen)

        if (includeAnswer) {
            // Pointer to question name at offset 12 (0xC00C)
            writeU16(out, 0xC00C)
            writeU16(out, question.qType)
            writeU16(out, question.qClass)
            writeU32(out, ttlSeconds.toLong())
            if (question.qType == TYPE_A) {
                writeU16(out, 4)
                out.write(byteArrayOf(0, 0, 0, 0))
            } else {
                writeU16(out, 16)
                out.write(ByteArray(16)) // ::
            }
        }
        return out.toByteArray()
    }

    fun buildErrorResponse(txId: Int, reqFlags: Int, rcode: Int): ByteArray {
        val out = ByteArray(12)
        val rdBit = reqFlags and 0x0100
        PacketCodec.writeU16(out, 0, txId)
        PacketCodec.writeU16(out, 2, 0x8000 or rdBit or 0x0080 or (rcode and 0x0F))
        return out
    }

    /**
     * Extracts minimum TTL (in seconds) across answer records of a DNS response for caching.
     */
    fun extractMinTtl(response: ByteArray, length: Int = response.size, maxTtl: Int = 600): Int {
        if (length < 12) return 0
        val rcode = response[3].toInt() and 0x0F
        if (rcode != RCODE_NOERROR) return 0
        val qdCount = PacketCodec.readU16(response, 4)
        val anCount = PacketCodec.readU16(response, 6)
        if (anCount == 0) return 0

        var pos = 12
        repeat(qdCount) {
            val res = readDomainName(response, 0, length, pos) ?: return 0
            pos = res.nextOffset + 4
            if (pos > length) return 0
        }

        var minTtl = maxTtl
        var found = false
        repeat(anCount) {
            val res = readDomainName(response, 0, length, pos) ?: return if (found) minTtl else 0
            pos = res.nextOffset
            if (pos + 10 > length) return if (found) minTtl else 0
            val ttl = PacketCodec.readU32(response, pos + 4)
            val rdLength = PacketCodec.readU16(response, pos + 8)
            pos += 10 + rdLength
            if (pos > length) return if (found) minTtl else 0
            val clamped = ttl.coerceIn(0L, maxTtl.toLong()).toInt()
            if (!found || clamped < minTtl) {
                minTtl = clamped
                found = true
            }
        }
        return if (found) minTtl else 0
    }

    /**
     * Rewrites the 2-byte transaction ID of a cached DNS response copy.
     */
    fun withTransactionId(response: ByteArray, txId: Int): ByteArray {
        val copy = response.copyOf()
        if (copy.size >= 2) {
            PacketCodec.writeU16(copy, 0, txId)
        }
        return copy
    }

    private data class NameResult(val name: String, val nextOffset: Int)

    private fun readDomainName(
        packet: ByteArray,
        msgStart: Int,
        msgEnd: Int,
        startPos: Int
    ): NameResult? {
        val sb = StringBuilder()
        var pos = startPos
        var nextOffset = -1
        var jumped = false
        var jumps = 0

        while (pos < msgEnd) {
            val len = packet[pos].toInt() and 0xFF
            if (len == 0) {
                if (!jumped) nextOffset = pos + 1
                return NameResult(sb.toString(), if (nextOffset != -1) nextOffset else pos + 1)
            }

            if ((len and 0xC0) == 0xC0) {
                if (pos + 1 >= msgEnd) return null
                val ptr = ((len and 0x3F) shl 8) or (packet[pos + 1].toInt() and 0xFF)
                val target = msgStart + ptr
                if (target >= msgEnd || target < msgStart) return null
                if (!jumped) {
                    nextOffset = pos + 2
                    jumped = true
                }
                pos = target
                jumps++
                if (jumps > 12) return null // Prevent compression pointer loops
            } else if ((len and 0xC0) == 0) {
                pos++
                if (pos + len > msgEnd) return null
                if (sb.length + len + 1 > 255) return null
                if (sb.isNotEmpty()) sb.append('.')
                for (i in 0 until len) {
                    val c = packet[pos + i].toInt() and 0xFF
                    sb.append(c.toChar())
                }
                pos += len
            } else {
                return null
            }
        }
        return null
    }

    private fun writeU16(out: ByteArrayOutputStream, value: Int) {
        out.write((value ushr 8) and 0xFF)
        out.write(value and 0xFF)
    }

    private fun writeU32(out: ByteArrayOutputStream, value: Long) {
        out.write(((value ushr 24) and 0xFF).toInt())
        out.write(((value ushr 16) and 0xFF).toInt())
        out.write(((value ushr 8) and 0xFF).toInt())
        out.write((value and 0xFF).toInt())
    }
}
