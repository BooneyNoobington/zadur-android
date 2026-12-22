package de.zadur.core.git

import de.zadur.core.model.Manifest
import de.zadur.core.model.SceneFile
import de.zadur.core.model.TextStats
import de.zadur.core.model.WikiEntry

/** Builds version commit messages with Zadur's exact German subjects and Crea- trailers. */
data class VersionMessage(
    val subject: String,
    val trailers: List<String>,
    val wordsDelta: Int
) {
    val text: String get() = "$subject\n\n${trailers.joinToString("\n")}\n"

    companion object {
        const val FEEDBACK_FOLDER = "feedback"
        const val SIGNERS_FOLDER = "signers"

        fun comparedPaths(changed: Collection<String>): List<String> =
            changed.toSortedSet().filter { it == Manifest.FILE_NAME || sceneIdOfPath(it) != null }

        fun build(
            changed: Collection<String>,
            manifest: Manifest,
            before: Map<String, ByteArray>,
            scene: (String) -> SceneFile?,
            totalWords: Int,
            activeMinutes: Int? = null,
            customSubject: String? = null,
            extraTrailers: List<String> = emptyList()
        ): VersionMessage {
            val edited = mutableListOf<String>()
            val added = mutableListOf<String>()
            val removed = mutableListOf<String>()
            var delta = 0
            var structureChanged = false
            var feedbackChanged = false
            var wikiChanged = false
            var signersChanged = false
            var wordsChanged = false
            val touchedScenes = mutableListOf<String>()

            for (path in changed.toSortedSet()) {
                if (path == Manifest.FILE_NAME) {
                    val last = before[path]?.let {
                        try {
                            Manifest.parse(it.toString(Charsets.UTF_8))
                        } catch (_: Exception) {
                            null
                        }
                    }
                    if (last != null && manifest.copy(words = last.words) == last) {
                        wordsChanged = true
                    } else {
                        structureChanged = true
                    }
                    continue
                }
                if (path.startsWith("$FEEDBACK_FOLDER/")) {
                    feedbackChanged = true
                    continue
                }
                if (path.startsWith("${WikiEntry.FOLDER}/")) {
                    wikiChanged = true
                    continue
                }
                if (path.startsWith("$SIGNERS_FOLDER/")) {
                    signersChanged = true
                    continue
                }
                val id = sceneIdOfPath(path) ?: continue
                touchedScenes.add(id)

                val last = before[path]?.let { SceneFile.parse(id, it.toString(Charsets.UTF_8)) }
                val now = scene(id)
                delta += (now?.let { TextStats.words(it.body) } ?: 0) - (last?.let { TextStats.words(it.body) } ?: 0)
                when {
                    last == null && now != null -> added.add(now.displayTitle)
                    last != null && now == null -> removed.add(last.displayTitle)
                    now != null -> edited.add(now.displayTitle)
                }
            }

            val parts = mutableListOf<String>()
            if (edited.isNotEmpty()) parts.add("Bearbeitet: ${list(edited)}")
            if (added.isNotEmpty()) parts.add("Neu: ${list(added)}")
            if (removed.isNotEmpty()) parts.add("Entfernt: ${list(removed)}")
            if (structureChanged) parts.add("Struktur geändert")
            if (feedbackChanged) parts.add("Feedback")
            if (wikiChanged) parts.add("Wiki")
            if (signersChanged) parts.add("Signatur-Schlüssel")
            if (wordsChanged) parts.add("Wörterbuch")
            if (parts.isEmpty()) parts.add("Sonstige Änderungen")
            val finalParts = if (customSubject != null) mutableListOf(customSubject) else parts
            if (delta != 0) finalParts.add("${signed(delta)} Wörter")

            val trailers = mutableListOf(
                "Crea-Words: $totalWords",
                "Crea-Words-Delta: ${signed(delta)}"
            )
            if (activeMinutes != null && activeMinutes > 0) {
                trailers.add("Crea-Active-Minutes: $activeMinutes")
            }
            if (touchedScenes.isNotEmpty()) {
                trailers.add("Crea-Scenes: ${touchedScenes.joinToString(",")}")
            }
            trailers.addAll(extraTrailers)

            return VersionMessage(
                subject = finalParts.joinToString(" · "),
                trailers = trailers,
                wordsDelta = delta
            )
        }

        fun sceneIdOfPath(path: String): String? {
            val prefix = "${SceneFile.FOLDER}/"
            return if (path.startsWith(prefix) && path.endsWith(".md")) {
                path.removePrefix(prefix).removeSuffix(".md")
            } else null
        }

        fun list(titles: List<String>): String {
            val quoted = titles.map { "„$it“" }
            if (quoted.size <= 3) return quoted.joinToString(", ")
            return "${quoted.take(2).joinToString(", ")} und ${quoted.size - 2} weitere"
        }

        fun signed(n: Int): String = if (n > 0) "+$n" else "$n"

        fun adopted(experimentName: String, branch: String, tip: String, words: Int): String =
            "Experiment „$experimentName“ übernommen\n\nCrea-Words: $words\nCrea-Adopted-From: $branch $tip\n"

        fun merged(upstream: String, tip: String, words: Int): String =
            "Mit dem Server zusammengeführt\n\nCrea-Words: $words\nCrea-Merged-From: $upstream $tip\n"
    }
}
