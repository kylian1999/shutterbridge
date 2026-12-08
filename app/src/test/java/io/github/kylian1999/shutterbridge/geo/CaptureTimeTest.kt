package io.github.kylian1999.shutterbridge.geo

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import java.io.File
import java.time.Instant
import java.time.LocalDateTime
import java.time.ZoneId

class CaptureTimeTest {
    private fun utc(text: String) = Instant.parse(text).toEpochMilli()
    private fun fix(time: String, zone: String?) = Fix(utc(time), 52.37, 4.89, null, 5f, zone)

    @Test fun noRouteMeansDutchWinterTime() {
        val r = CaptureTime.resolve(LocalDateTime.parse("2026-12-01T23:46:43"), null)
        assertEquals(utc("2026-12-01T22:46:43Z"), r.epochMillis)
        assertEquals("+01:00", r.offsetText)
    }

    @Test fun noRouteMeansDutchSummerTime() {
        val r = CaptureTime.resolve(LocalDateTime.parse("2025-07-11T14:00:00"), null)
        assertEquals(utc("2025-07-11T12:00:00Z"), r.epochMillis)
        assertEquals("+02:00", r.offsetText)
    }

    @Test fun routeAbroadUsesThatZone() {
        // Phone was in Brisbane (+10) that evening; the camera clock showed local time there.
        val track = Track(listOf(fix("2025-12-22T13:30:00Z", "Australia/Brisbane")))
        val r = CaptureTime.resolve(LocalDateTime.parse("2025-12-22T23:38:55"), track)
        assertEquals(utc("2025-12-22T13:38:55Z"), r.epochMillis)
        assertEquals(ZoneId.of("Australia/Brisbane"), r.zone)
        assertEquals("+10:00", r.offsetText)
    }

    @Test fun routeInTheNetherlandsIgnoresWrongCameraZone() {
        // Camera set to +10 but you were home: the clock time counts, read as Dutch time.
        val track = Track(listOf(fix("2025-12-22T22:00:00Z", "Europe/Amsterdam")))
        val r = CaptureTime.resolve(LocalDateTime.parse("2025-12-22T23:38:55"), track)
        assertEquals(utc("2025-12-22T22:38:55Z"), r.epochMillis)
    }

    @Test fun zoneFromFarAwayFixIsNotUsed() {
        val track = Track(listOf(fix("2025-12-01T10:00:00Z", "Australia/Brisbane")))
        assertNull(track.zoneAt(utc("2025-12-22T22:00:00Z")))
        val r = CaptureTime.resolve(LocalDateTime.parse("2025-12-22T23:38:55"), track)
        assertEquals("+01:00", r.offsetText)
    }

    @Test fun oldTrackFilesWithoutZoneStillLoad() {
        val dir = createTempDir()
        File(dir, "track.csv").writeText("1766410735000,52.37,4.89,,5.0\n")
        TrackStore.append(dir, Fix(1766410800000, 52.38, 4.90, 3.0, 4f, "Europe/Amsterdam"))
        val track = TrackStore.load(dir)
        assertEquals(2, track.size)
        assertEquals(ZoneId.of("Europe/Amsterdam"), track.zoneAt(1766410735000))
        dir.deleteRecursively()
    }
}
