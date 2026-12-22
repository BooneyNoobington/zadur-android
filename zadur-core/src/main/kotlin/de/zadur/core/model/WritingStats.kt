package de.zadur.core.model

import de.zadur.core.git.GitCommit
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import java.io.File
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId

/** Writing statistics derived from the repository history (Crea-Words / Crea-Words-Delta / Crea-Active-Minutes). */
data class WritingStats(
    val progress: List<Point>,
    val days: List<Day>
) {
    data class Point(val commit: String, val date: Instant, val words: Int)

    data class Day(
        val day: LocalDate,
        val words: Int,
        val minutes: Int,
        val versions: Int
    )

    data class RangeTotal(val words: Int, val minutes: Int, val days: Int)

    internal data class VersionSample(val date: Instant, val delta: Int, val minutes: Int)

    fun day(date: LocalDate): Day? = days.firstOrNull { it.day == date }

    fun total(from: LocalDate, toExclusive: LocalDate): RangeTotal {
        val matching = days.filter { !it.day.isBefore(from) && it.day.isBefore(toExclusive) }
        return RangeTotal(
            words = matching.sumOf { it.words },
            minutes = matching.sumOf { it.minutes },
            days = matching.size
        )
    }

    /** Consecutive writing days (words > 0 or >= 5 active minutes). Today doesn't break the streak while empty. */
    fun streak(today: LocalDate = LocalDate.now()): Int {
        val wrote = days.filter { it.words > 0 || it.minutes >= 5 }.map { it.day }.toSet()
        var cursor = if (today in wrote) today else today.minusDays(1)
        var count = 0
        while (cursor in wrote) {
            count++
            cursor = cursor.minusDays(1)
        }
        return count
    }

    fun wordsToday(
        lastVersion: GitCommit?,
        totalWords: Int,
        today: LocalDate = LocalDate.now()
    ): Int {
        val saved = day(today)?.words ?: 0
        val lastSaved = lastVersion?.let { v ->
            v.trailers["Words"]?.toIntOrNull()
                ?: progress.lastOrNull { it.commit == v.hash }?.words
        } ?: totalWords
        return saved + (totalWords - lastSaved)
    }

    companion object {
        val EMPTY = WritingStats(emptyList(), emptyList())

        internal fun aggregateDays(
            versions: List<VersionSample>,
            zone: ZoneId = ZoneId.systemDefault()
        ): List<Day> {
            val byDay = LinkedHashMap<LocalDate, Day>()
            for (v in versions) {
                val d = v.date.atZone(zone).toLocalDate()
                val cur = byDay[d] ?: Day(d, 0, 0, 0)
                byDay[d] = cur.copy(
                    words = cur.words + v.delta,
                    minutes = cur.minutes + v.minutes,
                    versions = cur.versions + 1
                )
            }
            return byDay.values.sortedBy { it.day }
        }

        fun wordCountsFile(bookDir: File): File =
            File(File(bookDir, SceneFile.DEVICE_FOLDER), "zadur-word-counts.json")

        fun loadWordCounts(file: File?): MutableMap<String, Int> {
            if (file == null || !file.isFile) return mutableMapOf()
            return try {
                Json.decodeFromString<Map<String, Int>>(file.readText(Charsets.UTF_8)).toMutableMap()
            } catch (_: Exception) {
                mutableMapOf()
            }
        }

        fun saveWordCounts(counts: Map<String, Int>, file: File?) {
            if (file == null) return
            try {
                file.parentFile?.mkdirs()
                val tmp = File(file.parentFile, "${file.name}.tmp")
                tmp.writeText(Json.encodeToString(counts), Charsets.UTF_8)
                if (!tmp.renameTo(file)) {
                    file.writeText(Json.encodeToString(counts), Charsets.UTF_8)
                    tmp.delete()
                }
            } catch (_: Exception) {
            }
        }
    }
}
