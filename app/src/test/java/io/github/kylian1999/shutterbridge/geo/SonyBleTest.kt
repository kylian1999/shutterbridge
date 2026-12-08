package io.github.kylian1999.shutterbridge.geo

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.ZoneId
import java.time.ZonedDateTime
import java.util.UUID

class SonyBleTest {
    private fun hex(b: ByteArray) = b.joinToString("") { "%02x".format(it) }

    @Test fun packetMatchesPublishedExample() {
        // Example from the protocol notes: 20.077731 N, 110.3332775 E, 2020-11-05 04:02:42 UTC, UTC+8.
        val t = ZonedDateTime.of(2020, 11, 5, 4, 2, 42, 0, ZoneId.of("UTC")).toInstant().toEpochMilli()
        val p = SonyBle.locationPacket(20.077731, 110.3332775, t, ZoneId.of("Asia/Shanghai"), true)
        assertEquals(95, p.size)
        val expected = "005d0802fc030000101010" + "0bf79e5e" + "41c385a7" + "07e40b0504022a" + "00".repeat(65) + "01e0" + "0000"
        assertEquals(expected, hex(p))
    }

    @Test fun dutchSummerAndWinterTime() {
        val ams = ZoneId.of("Europe/Amsterdam")
        val summer = ZonedDateTime.of(2026, 7, 1, 12, 0, 0, 0, ams).toInstant().toEpochMilli()
        val winter = ZonedDateTime.of(2026, 12, 8, 12, 0, 0, 0, ams).toInstant().toEpochMilli()
        val s = SonyBle.locationPacket(52.0, 4.3, summer, ams, true)
        val w = SonyBle.locationPacket(52.0, 4.3, winter, ams, true)
        assertEquals("003c003c", hex(s.copyOfRange(91, 95))) // +60 standard, +60 DST
        assertEquals("003c0000", hex(w.copyOfRange(91, 95)))
        assertEquals("0a", hex(s.copyOfRange(23, 24))) // 12:00 CEST = 10:00 UTC
    }

    @Test fun withoutTimeZoneAndNegativeCoordinates() {
        val p = SonyBle.locationPacket(-33.8688, -70.6693, 0L, ZoneId.of("UTC"), false)
        assertEquals(91, p.size)
        assertEquals("0059", hex(p.copyOfRange(0, 2)))
        assertEquals(0x00, p[5].toInt())
        assertEquals((-33.8688 * 1e7).toInt(), java.nio.ByteBuffer.wrap(p, 11, 4).int)
    }

    @Test fun configAndIds() {
        assertTrue(SonyBle.wantsTimeZone(byteArrayOf(0x06, 0x10, 0x00, 0x9c.toByte(), 0x02, 0x00)))
        assertFalse(SonyBle.wantsTimeZone(byteArrayOf(0x06, 0x10, 0x00, 0x9c.toByte(), 0x00, 0x00)))
        assertEquals(0xDD11, SonyBle.shortId(UUID.fromString("0000dd11-0000-1000-8000-00805f9b34fb")))
        val advert = SonyBle.parseAdvert(byteArrayOf(0x03, 0x00, 0x64, 0x00, 0x45, 0x31, 0x22, 0xeb.toByte(), 0x00, 0x21, 0x40, 0x00, 0x00))!!
        assertEquals(false, advert.locationLinkOn)
        assertEquals(null, SonyBle.parseAdvert(byteArrayOf(0x01, 0x00, 0x00, 0x00)))
    }
}
