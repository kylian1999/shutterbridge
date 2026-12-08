package io.github.kylian1999.shutterbridge.camera

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Test
import java.nio.ByteBuffer
import java.nio.ByteOrder

class SonyPropsTest {
    @Test fun parsesEnumAndRangeDescriptors() {
        val bb = ByteBuffer.allocate(200).order(ByteOrder.LITTLE_ENDIAN)
        bb.putLong(2)
        // FNumber: UINT16, rw, enabled, default 400, current 450, enum (shown: 2 values, settable: 3 values)
        bb.putShort(0x5007).putShort(4).put(1).put(1).putShort(400).putShort(450).put(2)
        bb.putShort(2).putShort(400).putShort(450)
        bb.putShort(3).putShort(400).putShort(450).putShort(560)
        // Battery: INT8, read-only, range -1..100
        bb.putShort(0xD218.toShort()).putShort(1).put(0).put(1).put(0).put(57).put(1).put(-1).put(100).put(1)
        val props = SonyProps.parseAll(bb.array().copyOf(bb.position()))
        assertEquals(2, props.size)
        val f = props[0]
        assertEquals(450L, f.value); assertEquals(listOf(400L, 450L, 560L), f.choices); assertEquals(true, f.canChange)
        val bat = props[1]
        assertEquals(57L, bat.value); assertEquals(-1L..100L, bat.range); assertEquals(false, bat.canChange)
    }

    @Test fun formatsLikeTheCamera() {
        java.util.Locale.setDefault(java.util.Locale.US)
        assertEquals("f/4.5", SonyProps.format(SonyProps.F_NUMBER, 450))
        assertEquals("f/11", SonyProps.format(SonyProps.F_NUMBER, 1100))
        assertEquals("1/6", SonyProps.format(SonyProps.SHUTTER, 0x00010006))
        assertEquals("2.5\"", SonyProps.format(SonyProps.SHUTTER, 0x0019000A))
        assertEquals("30\"", SonyProps.format(SonyProps.SHUTTER, 0x001E0001))
        assertEquals("AUTO", SonyProps.format(SonyProps.ISO, 0xFFFFFF))
        assertEquals("800", SonyProps.format(SonyProps.ISO, 800))
        assertEquals("−1", SonyProps.format(SonyProps.EXPOSURE_BIAS, -1000L and 0xFFFF))
        assertEquals("+0.3", SonyProps.format(SonyProps.EXPOSURE_BIAS, 300))
        assertEquals("±0", SonyProps.format(SonyProps.EXPOSURE_BIAS, 0))
        assertEquals("A", SonyProps.format(SonyProps.EXPOSURE_MODE, 3))
    }

    @Test fun encodesAndFindsLiveViewJpeg() {
        assertArrayEquals(byteArrayOf(0x18, 0xFC.toByte()), SonyProps.encode(3, -1000))
        val jpeg = byteArrayOf(0xFF.toByte(), 0xD8.toByte(), 1, 2, 0xFF.toByte(), 0xD9.toByte())
        val obj = ByteBuffer.allocate(16 + jpeg.size).order(ByteOrder.LITTLE_ENDIAN).putInt(16).putInt(jpeg.size).putLong(0).put(jpeg).array()
        assertArrayEquals(jpeg, SonyProps.liveViewJpeg(obj))
    }
}
