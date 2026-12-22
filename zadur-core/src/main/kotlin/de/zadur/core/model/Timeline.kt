package de.zadur.core.model

import java.time.LocalDateTime
import java.time.ZoneOffset

/** A point in story time parsed from scene Datum / Uhrzeit facts. */
data class StoryTime(
    val year: Int,
    val month: Int? = null,
    val day: Int? = null,
    val minutes: Int? = null
) : Comparable<StoryTime> {

    private val sortKey: IntArray
        get() = intArrayOf(year, month ?: 0, day ?: 0, minutes ?: -1)

    override fun compareTo(other: StoryTime): Int {
        val a = sortKey
        val b = other.sortKey
        for (i in a.indices) {
            if (a[i] != b[i]) return a[i].compareTo(b[i])
        }
        return 0
    }

    val decimalYear: Double
        get() {
            val m = ((month ?: 7) - 1) / 12.0
            val d = ((day ?: if (month == null) 1 else 15) - 1) / 365.0
            val t = (minutes ?: (12 * 60)) / (365.0 * 1440.0)
            return year + m + d + t
        }

    val approximateEpochSeconds: Long
        get() = try {
            val m = (month ?: 7).coerceIn(1, 12)
            val d = (day ?: if (month == null) 1 else 15).coerceIn(1, 28)
            val mins = (minutes ?: 720).coerceIn(0, 1439)
            LocalDateTime.of(year, m, d, mins / 60, mins % 60).toEpochSecond(ZoneOffset.UTC)
        } catch (_: Exception) {
            0L
        }

    companion object {
        private val months = mapOf(
            "januar" to 1, "jänner" to 1, "februar" to 2, "märz" to 3, "maerz" to 3,
            "april" to 4, "mai" to 5, "juni" to 6, "juli" to 7, "august" to 8,
            "september" to 9, "oktober" to 10, "november" to 11, "dezember" to 12,
            "january" to 1, "february" to 2, "march" to 3, "may" to 5, "june" to 6,
            "july" to 7, "october" to 10, "december" to 12
        )
        private val seasons = mapOf(
            "frühling" to 4, "frühjahr" to 4, "sommer" to 7, "herbst" to 10, "winter" to 1,
            "spring" to 4, "summer" to 7, "autumn" to 10, "fall" to 10
        )

        private val isoRegex = Regex("""^(\d{4})-(\d{1,2})-(\d{1,2})""")
        private val deNumRegex = Regex("""^(\d{1,2})\.\s*(\d{1,2})\.\s*(\d{4})""")
        private val dayMonthYearRegex = Regex("""^(\d{1,2})\.?\s+([a-zäöü]+)\s+(\d{3,4})""")
        private val wordYearRegex = Regex("""^([a-zäöü]+)\s+(\d{3,4})""")
        private val monthYearRegex = Regex("""^(\d{1,2})/(\d{4})$""")
        private val yearOnlyRegex = Regex("""^(\d{3,4})$""")
        private val timeRegex = Regex("""^(\d{1,2})(?:[:.](\d{2}))?\s*(?:uhr)?$""")

        fun parse(date: String, time: String? = null): StoryTime? {
            val text = date.trim().lowercase()
            val mins = time?.let(::parseTime)

            isoRegex.find(text)?.let { m ->
                val y = m.groupValues[1].toIntOrNull()
                val mo = m.groupValues[2].toIntOrNull()
                val d = m.groupValues[3].toIntOrNull()
                if (y != null && mo in 1..12 && d in 1..31) return StoryTime(y, mo, d, mins)
            }
            deNumRegex.find(text)?.let { m ->
                val d = m.groupValues[1].toIntOrNull()
                val mo = m.groupValues[2].toIntOrNull()
                val y = m.groupValues[3].toIntOrNull()
                if (y != null && mo in 1..12 && d in 1..31) return StoryTime(y, mo, d, mins)
            }
            dayMonthYearRegex.find(text)?.let { m ->
                val d = m.groupValues[1].toIntOrNull()
                val mo = months[m.groupValues[2]]
                val y = m.groupValues[3].toIntOrNull()
                if (y != null && mo != null && d != null) return StoryTime(y, mo, d, mins)
            }
            wordYearRegex.find(text)?.let { m ->
                val word = m.groupValues[1]
                val y = m.groupValues[2].toIntOrNull()
                if (y != null) {
                    months[word]?.let { return StoryTime(y, it, null, mins) }
                    seasons[word]?.let { return StoryTime(y, it, null, mins) }
                }
            }
            monthYearRegex.find(text)?.let { m ->
                val mo = m.groupValues[1].toIntOrNull()
                val y = m.groupValues[2].toIntOrNull()
                if (y != null && mo in 1..12) return StoryTime(y, mo, null, mins)
            }
            yearOnlyRegex.find(text)?.let { m ->
                val y = m.groupValues[1].toIntOrNull()
                if (y != null) return StoryTime(y, null, null, mins)
            }
            return null
        }

        fun parseTime(text: String): Int? {
            val trimmed = text.trim().lowercase()
            val m = timeRegex.find(trimmed) ?: return null
            val hour = m.groupValues[1].toIntOrNull() ?: return null
            if (hour >= 24) return null
            val minStr = m.groupValues[2]
            if (minStr.isEmpty() && !trimmed.contains("uhr")) return null
            val minute = minStr.toIntOrNull() ?: 0
            if (minute >= 60) return null
            return hour * 60 + minute
        }
    }
}

data class TimelineEntry(
    val sceneId: String,
    val title: String,
    val chapterTitle: String,
    val position: Int,
    val time: StoryTime?,
    val timeText: String,
    val place: String?,
    val isFlashback: Boolean
) {
    companion object {
        val DATE_KEYS = setOf("datum", "date", "tag")
        val TIME_KEYS = setOf("uhrzeit", "zeit", "time")
        val PLACE_KEYS = setOf("ort", "place", "schauplatz")
    }
}

fun Manifest.timeline(scene: (String) -> SceneFile?): List<TimelineEntry> {
    val entries = mutableListOf<TimelineEntry>()
    var latest: StoryTime? = null
    sceneIds.forEachIndexed { index, id ->
        val file = scene(id)
        val facts = effectiveFacts(id, file?.factList ?: emptyList())
        fun value(keys: Set<String>): String? =
            facts.firstOrNull { it.key.lowercase() in keys }?.value?.trim()?.takeIf { it.isNotEmpty() }

        val date = value(TimelineEntry.DATE_KEYS)
        val clock = value(TimelineEntry.TIME_KEYS)
        val time = date?.let { StoryTime.parse(it, clock) }
        val flashback = if (time != null && latest != null) time < latest!! else false
        if (time != null && !flashback) {
            latest = if (latest == null || time > latest!!) time else latest
        }
        entries.add(
            TimelineEntry(
                sceneId = id,
                title = file?.displayTitle ?: id,
                chapterTitle = chapterContaining(id)?.title ?: "",
                position = index + 1,
                time = time,
                timeText = listOfNotNull(date, clock).joinToString(" · "),
                place = value(TimelineEntry.PLACE_KEYS)?.let { Fact("", it).displayValue },
                isFlashback = flashback
            )
        )
    }
    return entries
}
