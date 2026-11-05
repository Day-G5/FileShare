package com.dextral.fileshare.media

import java.time.DayOfWeek
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.format.TextStyle
import java.time.temporal.TemporalAdjusters
import java.util.Locale

/** Picker tabs backed by MediaStore. */
enum class MediaKind { IMAGE, VIDEO, AUDIO, DOCUMENT }

/** Time filter chips. All bounds are epoch millis, end exclusive. */
sealed interface TimeFilter {
    data object Recent : TimeFilter // everything, newest first
    data object Today : TimeFilter
    data object ThisWeek : TimeFilter
    data object ThisMonth : TimeFilter
    data object ThisYear : TimeFilter
    data class Range(val startMs: Long, val endMsExclusive: Long) : TimeFilter

    /** null = unbounded. */
    fun bounds(nowMs: Long, zone: ZoneId = ZoneId.systemDefault()): LongRange? {
        val today = Instant.ofEpochMilli(nowMs).atZone(zone).toLocalDate()
        fun startOf(d: LocalDate) = d.atStartOfDay(zone).toInstant().toEpochMilli()
        val end = startOf(today.plusDays(1))
        return when (this) {
            Recent -> null
            Today -> startOf(today) until end
            ThisWeek -> startOf(today.with(TemporalAdjusters.previousOrSame(DayOfWeek.MONDAY))) until end
            ThisMonth -> startOf(today.withDayOfMonth(1)) until end
            ThisYear -> startOf(today.withDayOfYear(1)) until end
            is Range -> startMs until endMsExclusive
        }
    }
}

enum class SortOrder { NEWEST, OLDEST, LARGEST, SMALLEST, NAME }

/**
 * Where a file came from, derived from its folder. Known apps/folders get fixed keys;
 * anything else is keyed by its top-level-ish folder ("other:Pictures/Instagram").
 */
data class SourceKey(val id: String, val label: String) {
    companion object {
        val WHATSAPP = SourceKey("whatsapp", "WhatsApp")
        val TELEGRAM = SourceKey("telegram", "Telegram")
        val DOWNLOADS = SourceKey("downloads", "Downloads")
        val CAMERA = SourceKey("camera", "Camera")
        val SCREENSHOTS = SourceKey("screenshots", "Screenshots")
        val BLUETOOTH = SourceKey("bluetooth", "Bluetooth")
        val KNOWN = listOf(CAMERA, SCREENSHOTS, WHATSAPP, TELEGRAM, DOWNLOADS, BLUETOOTH)

        fun other(folder: String) = SourceKey("other:$folder", folder.substringAfterLast('/').ifEmpty { folder })
    }
}

object MediaSources {
    /**
     * Classifies a file by its folder. [relativePath] is MediaStore RELATIVE_PATH ("DCIM/Camera/"),
     * or on Android 9 and below a path derived from DATA relative to the storage root.
     */
    fun classify(relativePath: String?): SourceKey? {
        val p = relativePath?.replace('\\', '/')?.trim('/') ?: return null
        if (p.isEmpty()) return null
        val lower = p.lowercase(Locale.ROOT)
        return when {
            "whatsapp" in lower -> SourceKey.WHATSAPP
            "telegram" in lower -> SourceKey.TELEGRAM
            "screenshot" in lower -> SourceKey.SCREENSHOTS
            lower.startsWith("dcim/camera") || lower == "dcim" -> SourceKey.CAMERA
            "bluetooth" in lower -> SourceKey.BLUETOOTH
            lower.startsWith("download") -> SourceKey.DOWNLOADS
            else -> SourceKey.other(p.split('/').take(2).joinToString("/"))
        }
    }

    /** SQL LIKE patterns on the folder column that select [key]. Must agree with [classify]. */
    fun likePatterns(key: SourceKey): List<String> = when (key.id) {
        SourceKey.WHATSAPP.id -> listOf("%WhatsApp%")
        SourceKey.TELEGRAM.id -> listOf("%Telegram%")
        SourceKey.SCREENSHOTS.id -> listOf("%Screenshot%")
        SourceKey.CAMERA.id -> listOf("DCIM/Camera%", "DCIM/")
        SourceKey.BLUETOOTH.id -> listOf("%Bluetooth%")
        SourceKey.DOWNLOADS.id -> listOf("Download%")
        else -> listOf(key.id.removePrefix("other:") + "/%")
    }

    /** Android 9 and below: "/storage/emulated/0/DCIM/Camera/x.jpg" -> "DCIM/Camera/". */
    fun relativeFromData(data: String?): String? {
        if (data == null) return null
        val m = Regex("""^/storage/(?:emulated/\d+|[^/]+)/(.*/)?[^/]*$""").find(data) ?: return null
        return m.groupValues[1]
    }

    /** Chips to show: known sources first (in fixed order), then the busiest other folders. */
    fun chips(counts: Map<SourceKey, Int>, maxOthers: Int = 8): List<Pair<SourceKey, Int>> {
        val known = SourceKey.KNOWN.mapNotNull { k -> counts[k]?.takeIf { it > 0 }?.let { k to it } }
        val others = counts.filterKeys { it !in SourceKey.KNOWN }.filterValues { it > 0 }
            .toList().sortedByDescending { it.second }.take(maxOthers)
        return known + others
    }
}

object DateHeaders {
    /** "Today", "Yesterday", "This week"(skip), then "March 2026" style month headers. */
    fun label(dateMs: Long, nowMs: Long, zone: ZoneId = ZoneId.systemDefault(), locale: Locale = Locale.getDefault()): String {
        val d = Instant.ofEpochMilli(dateMs).atZone(zone).toLocalDate()
        val today = Instant.ofEpochMilli(nowMs).atZone(zone).toLocalDate()
        return when (d) {
            today -> "Today"
            today.minusDays(1) -> "Yesterday"
            else -> d.month.getDisplayName(TextStyle.FULL, locale) + " " + d.year
        }
    }
}

/** Escapes a user search term for `LIKE ? ESCAPE '\'`. */
fun likeEscape(term: String): String =
    "%" + term.replace("\\", "\\\\").replace("%", "\\%").replace("_", "\\_") + "%"
