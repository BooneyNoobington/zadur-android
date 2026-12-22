package de.zadur.android.platform

import android.content.Context
import android.view.textservice.SentenceSuggestionsInfo
import android.view.textservice.SpellCheckerSession
import android.view.textservice.SuggestionsInfo
import android.view.textservice.TextInfo
import android.view.textservice.TextServicesManager
import de.zadur.core.model.MisspelledWord
import de.zadur.core.model.SpellingHint
import de.zadur.core.model.SpellingReview
import de.zadur.core.model.SpellingRules
import de.zadur.core.model.Utf16Range
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.util.Locale

data class SpellingCheckResult(
    val misspellings: List<MisspelledWord>,
    val hints: List<SpellingHint>,
    val suggestionsByWord: Map<String, List<String>>
) {
    fun toFinds(): SpellingReview.Finds = SpellingReview.Finds(misspellings, hints)
}

/**
 * Android spell checker using TextServicesManager.SpellCheckerSession in the book's language,
 * combined with Zadur's shared SpellingRules (wiki names + genitives, book words, comment skipping,
 * and German apostrophe hints).
 */
class AndroidSpellChecker(private val context: Context) {
    private val wordRegex = Regex("""[\p{L}][\p{L}\p{Mn}\-']*[\p{L}]|[\p{L}]""")

    suspend fun check(
        text: String,
        language: String,
        wikiNames: Collection<String>,
        bookWords: Collection<String>,
        ignoredWords: Set<String>
    ): SpellingCheckResult = withContext(Dispatchers.Default) {
        val allowed = SpellingRules.allowedForms(wikiNames + bookWords) + ignoredWords
        val nameParts = SpellingRules.nameParts(wikiNames + bookWords)
        val hints = SpellingRules.apostropheHints(text, language, nameParts, allowed)
        val hintRanges = hints.map { it.range }

        val comments = SpellingRules.commentRanges(text)
        val tokens = wordRegex.findAll(text).mapNotNull { m ->
            val range = Utf16Range(m.range.first, m.range.last + 1)
            val word = m.value
            if (word.length < 2) return@mapNotNull null
            if (word in allowed) return@mapNotNull null
            if (comments.any { it.overlaps(range) }) return@mapNotNull null
            if (hintRanges.any { it.overlaps(range) }) return@mapNotNull null
            MisspelledWord(range, word)
        }.toList()

        if (tokens.isEmpty()) {
            return@withContext SpellingCheckResult(emptyList(), hints, emptyMap())
        }

        val uniqueWords = tokens.map { it.word }.distinct()
        val systemCheck = querySystemSpellChecker(uniqueWords, language)
        if (systemCheck == null) {
            // System has no spell-checker service installed (common on bare AOSP/GrapheneOS):
            // still return German apostrophe hints without false-positive red underlines!
            return@withContext SpellingCheckResult(emptyList(), hints, emptyMap())
        }

        val misspelled = tokens.filter { it.word in systemCheck.unknownWords }
        SpellingCheckResult(misspelled, hints, systemCheck.suggestions)
    }

    suspend fun suggestionsFor(word: String, language: String): List<String> = withContext(Dispatchers.Default) {
        val res = querySystemSpellChecker(listOf(word), language)
        res?.suggestions?.get(word) ?: emptyList()
    }

    private data class SystemResult(
        val unknownWords: Set<String>,
        val suggestions: Map<String, List<String>>
    )

    private suspend fun querySystemSpellChecker(words: List<String>, language: String): SystemResult? {
        val tsm = context.getSystemService(Context.TEXT_SERVICES_MANAGER_SERVICE) as? TextServicesManager ?: return null
        val locale = parseLocale(language)
        val deferred = CompletableDeferred<SystemResult?>()
        val unknown = LinkedHashSet<String>()
        val suggestions = LinkedHashMap<String, List<String>>()

        val listener = object : SpellCheckerSession.SpellCheckerSessionListener {
            override fun onGetSuggestions(results: Array<out SuggestionsInfo>?) {
                if (results != null) {
                    for (i in results.indices) {
                        val info = results[i] ?: continue
                        val word = words.getOrNull(i) ?: continue
                        val attrs = info.suggestionsAttributes
                        val inDict = (attrs and SuggestionsInfo.RESULT_ATTR_IN_THE_DICTIONARY) != 0
                        val looksTypo = (attrs and SuggestionsInfo.RESULT_ATTR_LOOKS_LIKE_TYPO) != 0
                        if (!inDict && looksTypo) {
                            unknown.add(word)
                            val list = (0 until info.suggestionsCount).mapNotNull { info.getSuggestionAt(it)?.takeIf { s -> s.isNotBlank() } }
                            if (list.isNotEmpty()) suggestions[word] = list
                        }
                    }
                }
                if (!deferred.isCompleted) deferred.complete(SystemResult(unknown, suggestions))
            }

            override fun onGetSentenceSuggestions(results: Array<out SentenceSuggestionsInfo>?) {
                if (results != null) {
                    for (i in results.indices) {
                        val ssi = results[i] ?: continue
                        val word = words.getOrNull(i) ?: continue
                        for (j in 0 until ssi.suggestionsCount) {
                            val info = ssi.getSuggestionsInfoAt(j) ?: continue
                            val attrs = info.suggestionsAttributes
                            val inDict = (attrs and SuggestionsInfo.RESULT_ATTR_IN_THE_DICTIONARY) != 0
                            val looksTypo = (attrs and SuggestionsInfo.RESULT_ATTR_LOOKS_LIKE_TYPO) != 0
                            if (!inDict && looksTypo) {
                                unknown.add(word)
                                val list = (0 until info.suggestionsCount).mapNotNull { info.getSuggestionAt(it)?.takeIf { s -> s.isNotBlank() } }
                                if (list.isNotEmpty()) suggestions[word] = list
                            }
                        }
                    }
                }
                if (!deferred.isCompleted) deferred.complete(SystemResult(unknown, suggestions))
            }
        }

        val session = withContext(Dispatchers.Main) {
            try {
                tsm.newSpellCheckerSession(null, locale, listener, false)
            } catch (_: Exception) {
                null
            }
        } ?: return null

        return try {
            val batch = words.take(250).map { TextInfo(it) }.toTypedArray()
            withContext(Dispatchers.Main) {
                session.getSentenceSuggestions(batch, 5)
            }
            withTimeoutOrNull(2500L) { deferred.await() }
        } catch (_: Exception) {
            null
        } finally {
            withContext(Dispatchers.Main) {
                try {
                    session.close()
                } catch (_: Exception) {
                }
            }
        }
    }

    private fun parseLocale(language: String): Locale {
        val parts = language.replace('_', '-').split('-').filter { it.isNotBlank() }
        return try {
            when {
                parts.size >= 2 -> Locale.Builder().setLanguage(parts[0]).setRegion(parts[1]).build()
                parts.firstOrNull().equals("de", true) -> Locale.GERMANY
                parts.firstOrNull().equals("en", true) -> Locale.US
                parts.isNotEmpty() -> Locale.Builder().setLanguage(parts[0]).build()
                else -> Locale.GERMANY
            }
        } catch (_: Exception) {
            Locale.GERMANY
        }
    }
}
