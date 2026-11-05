package com.dextral.fileshare.media

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDateTime
import java.time.ZoneId
import java.util.Locale

class MediaFiltersTest {
    private val zone = ZoneId.of("Europe/London")
    private fun ms(y: Int, mo: Int, d: Int, h: Int = 12) = LocalDateTime.of(y, mo, d, h, 0).atZone(zone).toInstant().toEpochMilli()

    // Wednesday 2026-11-04 12:00
    private val now = ms(2026, 11, 4)

    @Test
    fun timeBounds() {
        assertNull(TimeFilter.Recent.bounds(now, zone))
        val today = TimeFilter.Today.bounds(now, zone)!!
        assertTrue(ms(2026, 11, 4, 0) in today && ms(2026, 11, 4, 23) in today)
        assertTrue(ms(2026, 11, 3, 23) !in today)
        val week = TimeFilter.ThisWeek.bounds(now, zone)!!
        assertTrue(ms(2026, 11, 2, 0) in week) // Monday
        assertTrue(ms(2026, 11, 1, 23) !in week) // Sunday before
        assertTrue(ms(2026, 11, 1) in TimeFilter.ThisMonth.bounds(now, zone)!!)
        assertTrue(ms(2026, 10, 31) !in TimeFilter.ThisMonth.bounds(now, zone)!!)
        assertTrue(ms(2026, 1, 1, 0) in TimeFilter.ThisYear.bounds(now, zone)!!)
        assertEquals(5L until 10L, TimeFilter.Range(5, 10).bounds(now, zone))
    }

    @Test
    fun classifiesSources() {
        assertEquals(SourceKey.CAMERA, MediaSources.classify("DCIM/Camera/"))
        assertEquals(SourceKey.SCREENSHOTS, MediaSources.classify("Pictures/Screenshots/"))
        assertEquals(SourceKey.SCREENSHOTS, MediaSources.classify("DCIM/Screenshots/"))
        assertEquals(SourceKey.WHATSAPP, MediaSources.classify("Android/media/com.whatsapp/WhatsApp/Media/WhatsApp Images/"))
        assertEquals(SourceKey.TELEGRAM, MediaSources.classify("Pictures/Telegram/"))
        assertEquals(SourceKey.DOWNLOADS, MediaSources.classify("Download/"))
        assertEquals(SourceKey.BLUETOOTH, MediaSources.classify("Download/Bluetooth/"))
        assertEquals(SourceKey.other("Pictures/Instagram"), MediaSources.classify("Pictures/Instagram/"))
        assertNull(MediaSources.classify(null))
        assertNull(MediaSources.classify(""))
    }

    @Test
    fun legacyDataPathToRelative() {
        assertEquals("DCIM/Camera/", MediaSources.relativeFromData("/storage/emulated/0/DCIM/Camera/IMG_1.jpg"))
        assertEquals("", MediaSources.relativeFromData("/storage/emulated/0/x.jpg"))
        assertEquals("Music/", MediaSources.relativeFromData("/storage/1234-ABCD/Music/a.mp3"))
        assertNull(MediaSources.relativeFromData("/data/x"))
    }

    @Test
    fun chipsOnlyForSourcesWithFiles() {
        val chips = MediaSources.chips(
            mapOf(SourceKey.WHATSAPP to 3, SourceKey.CAMERA to 10, SourceKey.TELEGRAM to 0, SourceKey.other("Pictures/A") to 2, SourceKey.other("Pictures/B") to 5),
        )
        assertEquals(listOf("camera", "whatsapp", "other:Pictures/B", "other:Pictures/A"), chips.map { it.first.id })
    }

    @Test
    fun dateHeaders() {
        assertEquals("Today", DateHeaders.label(ms(2026, 11, 4, 1), now, zone, Locale.UK))
        assertEquals("Yesterday", DateHeaders.label(ms(2026, 11, 3), now, zone, Locale.UK))
        assertEquals("October 2026", DateHeaders.label(ms(2026, 10, 30), now, zone, Locale.UK))
    }

    @Test
    fun likeEscaping() {
        assertEquals("%50\\%\\_off%", likeEscape("50%_off"))
    }
}
