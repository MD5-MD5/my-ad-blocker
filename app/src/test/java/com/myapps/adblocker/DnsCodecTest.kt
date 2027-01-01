package com.myapps.adblocker

import com.myapps.adblocker.vpn.DnsCodec
import com.myapps.adblocker.vpn.PacketCodec
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test
import java.io.ByteArrayOutputStream

class DnsCodecTest {

    private fun buildDnsQuery(txId: Int, domain: String, qType: Int): ByteArray {
        val out = ByteArrayOutputStream()
        out.write((txId ushr 8) and 0xFF)
        out.write(txId and 0xFF)
        out.write(0x01); out.write(0x00) // RD=1
        out.write(0x00); out.write(0x01) // QDCOUNT=1
        out.write(0x00); out.write(0x00)
        out.write(0x00); out.write(0x00)
        out.write(0x00); out.write(0x00)
        domain.split('.').forEach { label ->
            out.write(label.length)
            out.write(label.toByteArray(Charsets.US_ASCII))
        }
        out.write(0x00)
        out.write((qType ushr 8) and 0xFF); out.write(qType and 0xFF)
        out.write(0x00); out.write(0x01) // IN
        return out.toByteArray()
    }

    @Test
    fun `parses query and builds zero IP A response`() {
        val query = buildDnsQuery(0x1234, "GoogleAds.G.DoubleClick.Net", DnsCodec.TYPE_A)
        val q = DnsCodec.parseQuestion(query)
        assertNotNull(q)
        assertEquals(0x1234, q!!.transactionId)
        assertEquals("googleads.g.doubleclick.net", q.domain)
        assertEquals(DnsCodec.TYPE_A, q.qType)

        val resp = DnsCodec.buildBlockedResponse(query, 0, q, DnsCodec.BlockMode.UNSPECIFIED_IP)
        assertEquals(0x1234, PacketCodec.readU16(resp, 0))
        assertEquals(0, resp[3].toInt() and 0x0F) // NOERROR
        assertEquals(1, PacketCodec.readU16(resp, 6)) // ANCOUNT = 1
        assertArrayEquals(byteArrayOf(0, 0, 0, 0), resp.copyOfRange(resp.size - 4, resp.size))
    }

    @Test
    fun `builds zero IPv6 AAAA response and empty HTTPS response`() {
        val aaaaQuery = buildDnsQuery(0xABCD, "ads.unity3d.com", DnsCodec.TYPE_AAAA)
        val aaaaQ = DnsCodec.parseQuestion(aaaaQuery)!!
        val aaaaResp = DnsCodec.buildBlockedResponse(aaaaQuery, 0, aaaaQ, DnsCodec.BlockMode.UNSPECIFIED_IP)
        assertEquals(1, PacketCodec.readU16(aaaaResp, 6))
        assertArrayEquals(ByteArray(16), aaaaResp.copyOfRange(aaaaResp.size - 16, aaaaResp.size))

        val httpsQuery = buildDnsQuery(0x5678, "ads.unity3d.com", DnsCodec.TYPE_HTTPS)
        val httpsQ = DnsCodec.parseQuestion(httpsQuery)!!
        val httpsResp = DnsCodec.buildBlockedResponse(httpsQuery, 0, httpsQ, DnsCodec.BlockMode.UNSPECIFIED_IP)
        assertEquals(0, PacketCodec.readU16(httpsResp, 6)) // Empty NOERROR
    }

    @Test
    fun `builds NXDOMAIN response`() {
        val query = buildDnsQuery(0x2222, "ads.inmobi.com", DnsCodec.TYPE_A)
        val q = DnsCodec.parseQuestion(query)!!
        val resp = DnsCodec.buildBlockedResponse(query, 0, q, DnsCodec.BlockMode.NXDOMAIN)
        assertEquals(DnsCodec.RCODE_NXDOMAIN, resp[3].toInt() and 0x0F)
        assertEquals(0, PacketCodec.readU16(resp, 6))
    }

    @Test
    fun `rejects compression pointer loop safely`() {
        val bad = byteArrayOf(
            0x00, 0x01, 0x01, 0x00, 0x00, 0x01, 0x00, 0x00, 0x00, 0x00, 0x00, 0x00,
            0xC0.toByte(), 0x0C // Points back to itself
        )
        assertNull(DnsCodec.parseQuestion(bad))
    }
}
