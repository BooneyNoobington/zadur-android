package de.zadur.android.editor

import android.annotation.SuppressLint
import android.content.Context
import android.content.MutableContextWrapper
import android.graphics.Color
import android.net.Uri
import android.os.Handler
import android.os.Looper
import android.view.ViewGroup
import android.view.inputmethod.InputMethodManager
import android.webkit.JavascriptInterface
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.webkit.WebViewAssetLoader
import de.zadur.core.model.MisspelledWord
import de.zadur.core.model.SpellingHint
import de.zadur.core.model.Utf16Range
import de.zadur.core.model.WikiEntry
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import kotlin.math.roundToInt

enum class EditorFormat(val raw: String, val label: String) {
    ITALIC("italic", "Kursiv"),
    BOLD("bold", "Fett"),
    QUOTE("quote", "Zitat"),
    COMMENT("comment", "Kommentar")
}

data class WikiAtCursor(val id: String, val title: String)

data class SpellingHelp(
    val range: Utf16Range,
    val word: String,
    val suggestions: List<String>,
    val reason: String? = null
)

/**
 * Single reusable CodeMirror 6 WebView editor matching ZadurMobile's WebEditor.swift API.
 * Served locally via WebViewAssetLoader with zero network access.
 */
@SuppressLint("SetJavaScriptEnabled")
class ZadurWebEditor(context: Context) {
    private val mainHandler = Handler(Looper.getMainLooper())
    private val json = Json { ignoreUnknownKeys = true }
    private val readySignal = CompletableDeferred<Unit>()

    var isReady by mutableStateOf(false)
        private set
    var activeFormats by mutableStateOf<Set<EditorFormat>>(emptySet())
        private set
    var wikiAtCursor by mutableStateOf<WikiAtCursor?>(null)
        private set
    var selectionForWiki by mutableStateOf("")
        private set
    var spellingAtCursor by mutableStateOf<SpellingHelp?>(null)
        private set
    var hasFocus by mutableStateOf(false)
        private set

    var onChange: (() -> Unit)? = null
    var onActivity: (() -> Unit)? = null
    var onWords: ((Int) -> Unit)? = null
    var onOpenWiki: ((String) -> Unit)? = null
    var onEscape: (() -> Unit)? = null
    var resolveSpellingHelp: ((Utf16Range, String, Boolean) -> SpellingHelp?)? = null

    private var lastNarrow: Boolean? = null
    private var lastFontSize: Int? = null
    private var lastDark: Boolean? = null

    private val appContext = context.applicationContext
    private val contextWrapper = MutableContextWrapper(appContext)

    fun attachActivityContext(activityContext: Context) {
        contextWrapper.baseContext = activityContext
    }

    fun detachActivityContext() {
        contextWrapper.baseContext = appContext
    }

    val webView: WebView = WebView(contextWrapper).apply {
        layoutParams = ViewGroup.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT,
            ViewGroup.LayoutParams.MATCH_PARENT
        )
        setBackgroundColor(Color.TRANSPARENT)
        isFocusable = true
        isFocusableInTouchMode = true
        settings.apply {
            javaScriptEnabled = true
            domStorageEnabled = false
            allowFileAccess = false
            allowContentAccess = false
            setSupportZoom(false)
            builtInZoomControls = false
            displayZoomControls = false
            cacheMode = WebSettings.LOAD_NO_CACHE
        }
        val assetLoader = WebViewAssetLoader.Builder()
            .addPathHandler("/assets/", WebViewAssetLoader.AssetsPathHandler(context.applicationContext))
            .build()
        webViewClient = object : WebViewClient() {
            override fun shouldInterceptRequest(view: WebView, request: WebResourceRequest): WebResourceResponse? =
                assetLoader.shouldInterceptRequest(request.url)

            override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest): Boolean =
                request.url.host != "appassets.androidplatform.net"
        }
        addJavascriptInterface(JsBridge(), "zadurAndroid")
        loadUrl("https://appassets.androidplatform.net/assets/editor/index.html")
    }

    private inner class JsBridge {
        @JavascriptInterface
        fun postMessage(rawJson: String) {
            mainHandler.post { handleJsMessage(rawJson) }
        }
    }

    private fun handleJsMessage(rawJson: String) {
        val obj = try {
            json.parseToJsonElement(rawJson).jsonObject
        } catch (_: Exception) {
            return
        }
        when (obj["type"]?.jsonPrimitive?.content) {
            "ready" -> {
                isReady = true
                if (!readySignal.isCompleted) readySignal.complete(Unit)
            }
            "changed" -> onChange?.invoke()
            "activity" -> onActivity?.invoke()
            "stats" -> {
                val words = obj["words"]?.jsonPrimitive?.intOrNull ?: 0
                onWords?.invoke(words)
            }
            "focus" -> {
                hasFocus = obj["focused"]?.jsonPrimitive?.booleanOrNull ?: false
            }
            "openWiki" -> {
                obj["id"]?.jsonPrimitive?.content?.let { onOpenWiki?.invoke(it) }
            }
            "escape" -> onEscape?.invoke()
            "format" -> {
                val next = buildSet {
                    if (obj["italic"]?.jsonPrimitive?.booleanOrNull == true) add(EditorFormat.ITALIC)
                    if (obj["bold"]?.jsonPrimitive?.booleanOrNull == true) add(EditorFormat.BOLD)
                    if (obj["quote"]?.jsonPrimitive?.booleanOrNull == true) add(EditorFormat.QUOTE)
                }
                if (next != activeFormats) activeFormats = next
            }
            "cursor" -> {
                val wikiId = obj["wikiId"]?.jsonPrimitive?.takeIf { !it.isString || it.content.isNotEmpty() }
                    ?.let { if (it.content == "null") null else it.content }
                val wikiTitle = obj["wikiTitle"]?.jsonPrimitive?.content ?: wikiId
                val nextWiki = if (wikiId != null && wikiTitle != null) WikiAtCursor(wikiId, wikiTitle) else null
                if (nextWiki != wikiAtCursor) wikiAtCursor = nextWiki

                val sel = obj["selection"]?.jsonPrimitive?.content.orEmpty()
                if (sel != selectionForWiki) selectionForWiki = sel

                val sp = obj["spelling"] as? JsonObject
                val nextHelp = if (sp != null) {
                    val from = sp["from"]?.jsonPrimitive?.intOrNull
                    val to = sp["to"]?.jsonPrimitive?.intOrNull
                    val word = sp["word"]?.jsonPrimitive?.content
                    val isHint = sp["kind"]?.jsonPrimitive?.content == "hint"
                    if (from != null && to != null && word != null) {
                        resolveSpellingHelp?.invoke(Utf16Range(from, to), word, isHint)
                    } else null
                } else null
                if (nextHelp != spellingAtCursor) spellingAtCursor = nextHelp
            }
        }
    }

    suspend fun waitUntilReady() {
        readySignal.await()
    }

    private suspend fun evalJs(script: String): String? {
        waitUntilReady()
        return withContext(Dispatchers.Main) {
            val result = CompletableDeferred<String?>()
            webView.evaluateJavascript(script) { value ->
                if (!result.isCompleted) result.complete(value)
            }
            result.await()
        }
    }

    private fun jsString(value: String): String = JsonPrimitive(value).toString()

    suspend fun load(text: String): Boolean {
        val raw = evalJs("window.zadur.load(${jsString(text)})") ?: return false
        if (raw == "null" || raw == "undefined") return false
        return try {
            val obj = json.parseToJsonElement(raw).jsonObject
            obj["length"]?.jsonPrimitive?.intOrNull == text.length
        } catch (_: Exception) {
            false
        }
    }

    suspend fun getText(): String? {
        val raw = evalJs("window.zadur.getText()") ?: return null
        if (raw == "null" || raw == "undefined") return null
        return try {
            json.decodeFromString<String>(raw)
        } catch (_: Exception) {
            null
        }
    }

    suspend fun replaceText(text: String) {
        evalJs("window.zadur.replaceText(${jsString(text)});")
    }

    suspend fun replaceRange(from: Int, to: Int, replacement: String) {
        evalJs("window.zadur.replaceRange($from, $to, ${jsString(replacement)});")
    }

    suspend fun replaceRanges(ranges: List<Utf16Range>, replacement: String) {
        val arr = buildJsonArray {
            for (r in ranges) add(buildJsonObject { put("from", r.from); put("to", r.to) })
        }
        evalJs("window.zadur.replaceRanges($arr, ${jsString(replacement)});")
    }

    suspend fun select(from: Int, to: Int) {
        evalJs("window.zadur.select($from, $to);")
    }

    suspend fun reveal(from: Int, to: Int) {
        evalJs("window.zadur.reveal($from, $to);")
    }

    suspend fun showTemporarily(from: Int, to: Int, focus: Boolean = false) {
        val fn = if (focus) "select" else "reveal"
        evalJs("window.zadur.$fn($from, $from); window.zadur.setSearchMatches([{from:$from,to:$to}], 0);")
        kotlinx.coroutines.delay(2800)
        evalJs("window.zadur.setSearchMatches([], -1);")
    }

    suspend fun setSearchMatches(ranges: List<Utf16Range>, current: Int?) {
        val arr = buildJsonArray {
            for (r in ranges) add(buildJsonObject { put("from", r.from); put("to", r.to) })
        }
        evalJs("window.zadur.setSearchMatches($arr, ${current ?: -1});")
    }

    suspend fun selection(): Utf16Range {
        val raw = evalJs("JSON.stringify(window.zadur.selection())") ?: return Utf16Range(0, 0)
        return try {
            val inner = json.decodeFromString<String>(raw)
            val obj = json.parseToJsonElement(inner).jsonObject
            Utf16Range(
                obj["from"]?.jsonPrimitive?.intOrNull ?: 0,
                obj["to"]?.jsonPrimitive?.intOrNull ?: 0
            )
        } catch (_: Exception) {
            Utf16Range(0, 0)
        }
    }

    suspend fun setWikiTerms(entries: List<WikiEntry>) {
        val arr = buildJsonArray {
            for (entry in entries) {
                val validNames = entry.names.map { it.trim() }.filter { it.isNotEmpty() }.distinct()
                if (validNames.isEmpty()) continue
                val factsArr = buildJsonArray {
                    for (f in entry.facts) {
                        add(buildJsonArray {
                            add(JsonPrimitive(f.key))
                            add(JsonPrimitive(f.displayValue))
                        })
                    }
                }
                for (name in validNames) {
                    add(buildJsonObject {
                        put("name", name)
                        put("id", entry.id)
                        put("title", entry.title)
                        put("kind", entry.kind.rawValue)
                        put("facts", factsArr)
                        put("summary", entry.summary)
                        if (entry.notMeant.isNotEmpty()) {
                            put("notMeant", JsonArray(entry.notMeant.map { JsonPrimitive(it) }))
                        }
                    })
                }
            }
        }
        evalJs("window.zadur.setWikiTerms($arr);")
    }

    suspend fun setMisspellings(misspellings: List<MisspelledWord>, hints: List<SpellingHint>) {
        val arr = buildJsonArray {
            for (m in misspellings) {
                add(buildJsonObject {
                    put("from", m.range.from)
                    put("to", m.range.to)
                    put("word", m.word)
                })
            }
            for (h in hints) {
                add(buildJsonObject {
                    put("from", h.range.from)
                    put("to", h.range.to)
                    put("word", h.word)
                    put("kind", "hint")
                })
            }
        }
        evalJs("window.zadur.setMisspellings($arr);")
    }

    suspend fun setCommentAuthor(name: String?) {
        val arg = if (name == null) "null" else jsString(name)
        evalJs("window.zadur.setCommentAuthor($arg);")
    }

    suspend fun applyBookSettings(quotes: String, language: String) {
        val patch = buildJsonObject {
            put("quotes", quotes)
            put("language", language)
        }
        evalJs("window.zadur.setSettings($patch);")
    }

    suspend fun fitLayout(widthDp: Float, fontScale: Float, userScale: Float, isDark: Boolean) {
        val narrow = widthDp < 780f
        val base = if (widthDp < 500f) 18f else 19f
        val sizePx = (base * fontScale * userScale).roundToInt().coerceIn(12, 56)
        if (narrow != lastNarrow || sizePx != lastFontSize) {
            lastNarrow = narrow
            lastFontSize = sizePx
            evalJs("document.documentElement.classList.toggle('zadur-narrow', $narrow); window.zadur.setSettings({fontSize:$sizePx});")
        }
        if (isDark != lastDark) {
            lastDark = isDark
            evalJs("document.documentElement.classList.toggle('zadur-dark', $isDark); document.documentElement.classList.toggle('zadur-light', ${!isDark});")
        }
    }

    suspend fun format(kind: EditorFormat) {
        evalJs("window.zadur.format(${jsString(kind.raw)});")
    }

    suspend fun insertTodo() {
        evalJs("window.zadur.format('todo');")
    }

    suspend fun insertComment(comment: String) {
        evalJs("window.zadur.insertComment(${jsString(comment)});")
    }

    suspend fun changeMinimal(newText: String) {
        val oldText = getText() ?: return
        if (oldText == newText) return
        var start = 0
        val minLen = minOf(oldText.length, newText.length)
        while (start < minLen && oldText[start] == newText[start]) start++
        var end = 0
        while (end < minLen - start && oldText[oldText.length - 1 - end] == newText[newText.length - 1 - end]) end++
        val replacement = newText.substring(start, newText.length - end)
        replaceRange(start, oldText.length - end, replacement)
    }

    fun hideKeyboard() {
        mainHandler.post {
            webView.evaluateJavascript("document.activeElement?.blur();", null)
            webView.clearFocus()
            val imm = webView.context.getSystemService(Context.INPUT_METHOD_SERVICE) as? InputMethodManager
            imm?.hideSoftInputFromWindow(webView.windowToken, 0)
        }
    }

    fun destroy() {
        mainHandler.post {
            (webView.parent as? ViewGroup)?.removeView(webView)
            webView.destroy()
        }
    }
}
