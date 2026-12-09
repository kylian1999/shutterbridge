package io.github.kylian1999.shutterbridge.qr

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class WifiQrTest {
    @Test fun standardCode() {
        assertEquals(WifiDetails("DIRECT-ab12:ZV-E10", "pass;word"), WifiQr.parse("WIFI:T:WPA;S:DIRECT-ab12:ZV-E10;P:pass\\;word;;"))
    }

    @Test fun sonyCode() {
        assertEquals(WifiDetails("DIRECT-8vE1:ZV-E10", "secret12", "ZV-E10"),
            WifiQr.parse("W01:S:8vE1;P:secret12;C:ZV-E10;M:AABBCCDDEEFF;"))
        assertEquals("DIRECT-x", WifiQr.parse("W01:S:DIRECT-x;P:p;")!!.ssid)
    }

    @Test fun notWifi() {
        assertNull(WifiQr.parse("https://example.com"))
        assertNull(WifiQr.parse("WIFI:T:WPA;P:nopass;;"))
    }

    @Test fun shapeHidesSecrets() {
        assertEquals("W01:S:ab;P:…;C:ZV;M:…;", WifiQr.shape("W01:S:ab;P:secret;C:ZV;M:AABB;"))
    }
}
