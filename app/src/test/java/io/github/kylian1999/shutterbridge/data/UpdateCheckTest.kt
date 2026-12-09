package io.github.kylian1999.shutterbridge.data

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class UpdateCheckTest {
    @Test fun newerVersions() {
        assertTrue(UpdateCheck.isNewer("0.5.0", "0.4.0"))
        assertTrue(UpdateCheck.isNewer("0.4.1", "0.4.0"))
        assertTrue(UpdateCheck.isNewer("1.0", "0.9.9"))
        assertTrue(UpdateCheck.isNewer("0.10.0", "0.9.0"))
    }

    @Test fun sameOrOlder() {
        assertFalse(UpdateCheck.isNewer("0.4.0", "0.4.0"))
        assertFalse(UpdateCheck.isNewer("0.4", "0.4.0"))
        assertFalse(UpdateCheck.isNewer("0.3.9", "0.4.0"))
        assertFalse(UpdateCheck.isNewer("0.4.0-beta", "0.4.0"))
    }
}
