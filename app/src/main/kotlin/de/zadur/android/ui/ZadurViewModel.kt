package de.zadur.android.ui

import android.app.Application
import android.net.Uri
import android.os.Build
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.documentfile.provider.DocumentFile
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import de.zadur.android.editor.EditorFormat
import de.zadur.android.editor.SpellingHelp
import de.zadur.android.editor.ZadurWebEditor
import de.zadur.android.platform.AndroidAppPrefs
import de.zadur.android.platform.AndroidPdfRenderer
import de.zadur.android.platform.AndroidSecrets
import de.zadur.android.platform.AndroidSpellChecker
import de.zadur.android.platform.ImageSanitizer
import de.zadur.android.platform.SpellingCheckResult
import de.zadur.android.platform.ThemeMode
import de.zadur.core.backup.Backup
import de.zadur.core.backup.BookCopy
import de.zadur.core.backup.ZipCheck
import de.zadur.core.crypto.BookSigners
import de.zadur.core.crypto.DetachedSignature
import de.zadur.core.crypto.Proof
import de.zadur.core.crypto.ProofSummary
import de.zadur.core.crypto.ServerCertificate
import de.zadur.core.crypto.ServerCertificates
import de.zadur.core.crypto.ServerTrust
import de.zadur.core.crypto.SignatureInfo
import de.zadur.core.crypto.SshPublicKey
import de.zadur.core.crypto.StampRecord
import de.zadur.core.crypto.TimestampAuthority
import de.zadur.core.crypto.TimestampClient
import de.zadur.core.crypto.UntrustedCertificateException
import de.zadur.core.export.BookContent
import de.zadur.core.export.BookExport
import de.zadur.core.export.ExportFormat
import de.zadur.core.export.ExportOptions
import de.zadur.core.export.ExportStamp
import de.zadur.core.git.BookVersions
import de.zadur.core.git.Experiment
import de.zadur.core.git.ExperimentChanges
import de.zadur.core.git.GitAuthor
import de.zadur.core.git.GitCommit
import de.zadur.core.git.HttpAuthRequiredException
import de.zadur.core.git.HttpLogin
import de.zadur.core.git.InMemoryMergeResult
import de.zadur.core.git.JGitEngine
import de.zadur.core.git.LocalBookSummary
import de.zadur.core.git.Milestone
import de.zadur.core.git.MobileBook
import de.zadur.core.git.SampleBook
import de.zadur.core.git.SceneVersion
import de.zadur.core.git.VersionMessage
import de.zadur.core.model.BookSearch
import de.zadur.core.model.Chapter
import de.zadur.core.model.CommentPlacement
import de.zadur.core.model.CriticMarkup
import de.zadur.core.model.Fact
import de.zadur.core.model.FeedbackEntry
import de.zadur.core.model.Manifest
import de.zadur.core.model.MergeDecisions
import de.zadur.core.model.NoteItem
import de.zadur.core.model.PageKind
import de.zadur.core.model.QuoteStyle
import de.zadur.core.model.SceneFile
import de.zadur.core.model.SceneStatus
import de.zadur.core.model.SpellingIssue
import de.zadur.core.model.SpellingReview
import de.zadur.core.model.StructureNode
import de.zadur.core.model.TextStats
import de.zadur.core.model.TimelineEntry
import de.zadur.core.model.Typography
import de.zadur.core.model.Utf16Range
import de.zadur.core.model.WikiEntry
import de.zadur.core.model.WikiKind
import de.zadur.core.model.WordComment
import de.zadur.core.model.WordDocument
import de.zadur.core.model.WritingStats
import de.zadur.core.model.timeline
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.time.Instant
import java.time.LocalDate
import java.time.LocalTime
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale

data class SceneRow(
    val id: String,
    val title: String,
    val words: Int,
    val status: SceneStatus?
)

data class ChapterRow(
    val id: String,
    val title: String,
    val partTitle: String?,
    val scenes: List<SceneRow>
)

data class PageRow(
    val id: String,
    val kind: PageKind,
    val scene: SceneRow
)

data class BookContentsUi(
    val front: List<PageRow> = emptyList(),
    val chapters: List<ChapterRow> = emptyList(),
    val back: List<PageRow> = emptyList(),
    val unplaced: List<SceneRow> = emptyList()
)

enum class ServerTask { LOAD, CONNECT, CHANGE_ADDRESS }

data class LoginRequest(val server: String, val pendingAction: suspend (HttpLogin) -> Unit)

data class ServerTaskNote(val text: String, val isConflict: Boolean = false)

data class OpenMergeState(
    val title: String,
    val oursLabel: String,
    val theirsLabel: String,
    val merge: InMemoryMergeResult,
    val decisions: MergeDecisions = MergeDecisions(),
    val onApply: suspend (MergeDecisions) -> Unit
)

data class ExportResult(
    val file: File,
    val format: ExportFormat,
    val stamp: ExportStamp
)

data class BookVersionEntry(
    val commit: GitCommit,
    val signature: SignatureInfo,
    val stamps: List<StampRecord>,
    val milestones: List<Milestone>
)

data class DetailsSnapshot(
    val sceneId: String?,
    val chapterId: String?,
    val partId: String?,
    val scene: SceneFile?,
    val chapter: Chapter?,
    val partTitle: String?,
    val partFacts: List<Fact>,
    val factRows: List<Fact>,
    val inheritedFacts: Map<String, String>
)

enum class ActiveSheet {
    NONE, SETTINGS, NEW_BOOK, VERLAUF, WIKI, COMMENTS, FEEDBACK,
    DETAILS, BOOK_DETAILS, STATS, TIMELINE, PROOFS, SPELLING,
    EXPERIMENTS, MILESTONE, SAVE_COPY, BACKUPS, EXPORT
}

class ZadurViewModel(application: Application) : AndroidViewModel(application) {
    val prefs = AndroidAppPrefs(application)
    val secrets = AndroidSecrets(application)
    val spellChecker = AndroidSpellChecker(application)
    val pdfRenderer = AndroidPdfRenderer()
    val editor = ZadurWebEditor(application)

    val booksDir: File = File(application.filesDir, "books").apply { mkdirs() }
    val defaultBackupsDir: File = File(application.filesDir, "backups").apply { mkdirs() }
    val exportsCacheDir: File = File(application.cacheDir, "exports").apply { mkdirs() }
    val proofsCacheDir: File = File(application.cacheDir, "proofs").apply { mkdirs() }

    val deviceName: String = Build.MODEL?.takeIf { it.isNotBlank() } ?: "Android-Gerät"

    // ---- Preferences state ----
    var authorName by mutableStateOf(prefs.authorName)
    var authorEmail by mutableStateOf(prefs.authorEmail)
    var checkSpelling by mutableStateOf(prefs.checkSpelling)
    var syncsByItself by mutableStateOf(prefs.syncsByItself)
    var signingEnabled by mutableStateOf(prefs.signingEnabled)
    var timestampsEnabled by mutableStateOf(prefs.timestampsEnabled)
    var textScale by mutableFloatStateOf(prefs.textScale)
    var dailyWordGoal by mutableIntStateOf(prefs.dailyWordGoal)
    var themeMode by mutableStateOf(prefs.themeMode)
    var backupKeepCount by mutableIntStateOf(prefs.backupKeepCount)
    var autoBackupEnabled by mutableStateOf(prefs.autoBackupEnabled)
    var backupTreeUri by mutableStateOf(prefs.backupTreeUri)

    // ---- Library state ----
    var localBooks by mutableStateOf<List<LocalBookSummary>>(emptyList())
    var busy by mutableStateOf(false)
    var statusMessage by mutableStateOf("")
    val protocolLog = mutableStateListOf<String>()

    // ---- Active book state ----
    private var currentBook: MobileBook? = null
    var openBookDir by mutableStateOf<File?>(null)
    var bookTitle by mutableStateOf<String?>(null)
    var manifest by mutableStateOf<Manifest?>(null)
    var contents by mutableStateOf(BookContentsUi())
    var selectedSceneId by mutableStateOf<String?>(null)
    var totalWords by mutableIntStateOf(0)
    var branchName by mutableStateOf(BookVersions.MAIN_VERSION_NAME)
    var currentBranchRef by mutableStateOf("main")
    var isOnExperiment by mutableStateOf(false)
    var hasServer by mutableStateOf(false)
    var serverAddress by mutableStateOf<String?>(null)
    var serverNote by mutableStateOf<String?>(null)
    var serverTaskNote by mutableStateOf<ServerTaskNote?>(null)
    var openFeedbackCount by mutableIntStateOf(0)
    var editorLocked by mutableStateOf(false)

    // ---- Sheets, dialogs, overlays ----
    var activeSheet by mutableStateOf(ActiveSheet.NONE)
    var serverTask by mutableStateOf<ServerTask?>(null)
    var serverInputAddress by mutableStateOf("")
    var loginNameInput by mutableStateOf("")
    var loginPasswordInput by mutableStateOf("")
    var loginRequest by mutableStateOf<LoginRequest?>(null)
    var untrustedCert by mutableStateOf<UntrustedCertificateException?>(null)
    private var certRetryAction: (suspend () -> Unit)? = null
    var unknownServerToConfirm by mutableStateOf<String?>(null)
    var openMerge by mutableStateOf<OpenMergeState?>(null)

    // ---- Secondary data loaded on demand ----
    var wikiEntries by mutableStateOf<List<WikiEntry>>(emptyList())
    var selectedWikiEntryId by mutableStateOf<String?>(null)
    var allNotes by mutableStateOf<List<NoteItem>>(emptyList())
    var feedbackEntries by mutableStateOf<List<FeedbackEntry>>(emptyList())
    var sceneHistory by mutableStateOf<List<SceneVersion>>(emptyList())
    var bookVersionEntries by mutableStateOf<List<BookVersionEntry>>(emptyList())
    var experiments by mutableStateOf<List<Experiment>>(emptyList())
    var milestones by mutableStateOf<List<Milestone>>(emptyList())
    var writingStats by mutableStateOf(WritingStats.EMPTY)
    var timelineEntries by mutableStateOf<List<TimelineEntry>>(emptyList())
    var detailsSnapshot by mutableStateOf<DetailsSnapshot?>(null)
    var backupsList by mutableStateOf<List<Backup.Info>>(emptyList())
    var lastExportResult by mutableStateOf<ExportResult?>(null)
    var proofSummaryText by mutableStateOf("")
    var isStamping by mutableStateOf(false)
    var allStamps by mutableStateOf<Map<String, List<StampRecord>>>(emptyMap())
    var bookSignersList by mutableStateOf<List<BookSigners.Signer>>(emptyList())
    var isOwnBook by mutableStateOf(false)

    // ---- Find & Replace ----
    var searchActive by mutableStateOf(false)
    var searchQuery by mutableStateOf("")
    var replaceQuery by mutableStateOf("")
    var searchCaseSensitive by mutableStateOf(false)
    var bookSearch by mutableStateOf(BookSearch())
    var currentMatchIndex by mutableStateOf<Int?>(null)

    // ---- Spelling ----
    private var lastSpellingResult by mutableStateOf(SpellingCheckResult(emptyList(), emptyList(), emptyMap()))
    private val ignoredWordsSession = LinkedHashSet<String>()
    var spellingIssues by mutableStateOf<List<SpellingIssue>>(emptyList())
    var spellingCheckingBook by mutableStateOf(false)
    private var spellingReview = SpellingReview()

    // ---- Background timers & tracking ----
    private var loadedSceneId: String? = null
    private var sceneDirty: Boolean = false
    private var saveDebounceJob: Job? = null
    private var spellingDebounceJob: Job? = null
    private var snapshotTimerJob: Job? = null
    private var statusClearJob: Job? = null
    private var activeMinutesCount = 0
    private var lastActivityMinute = -1L
    private var lastQuietSyncMillis = 0L

    init {
        wireEditorCallbacks()
        viewModelScope.launch {
            if (!prefs.seededSampleBook && MobileBook.scanLibrary(booksDir).isEmpty()) {
                try {
                    val sampleDir = MobileBook.uniqueBookDir(booksDir, SampleBook.TITLE)
                    SampleBook.create(sampleDir, ::currentAuthor, ::currentSigner).close()
                    prefs.seededSampleBook = true
                    log("Beispielbuch „${SampleBook.TITLE}“ angelegt")
                } catch (e: Exception) {
                    log("Beispielbuch fehlgeschlagen: ${e.message}")
                }
            }
            refreshLibrary()
        }
    }

    private fun wireEditorCallbacks() {
        editor.onChange = {
            if (loadedSceneId != null && loadedSceneId == selectedSceneId) {
                sceneDirty = true
                scheduleSaveScene()
                scheduleSpellingCheck()
            }
        }
        editor.onActivity = {
            val minute = System.currentTimeMillis() / 60_000L
            if (minute != lastActivityMinute) {
                lastActivityMinute = minute
                activeMinutesCount++
            }
        }
        editor.onWords = { count ->
            val sid = selectedSceneId
            if (sid != null && loadedSceneId == sid) updateLiveSceneWordCount(sid, count)
        }
        editor.onOpenWiki = { id ->
            selectedWikiEntryId = id
            activeSheet = ActiveSheet.WIKI
        }
        editor.onEscape = {
            if (searchActive) closeSearch()
        }
        editor.resolveSpellingHelp = { range, word, isHint ->
            if (isHint) {
                val hint = lastSpellingResult.hints.firstOrNull { it.range == range || it.word == word }
                if (hint != null) SpellingHelp(range, word, listOf(hint.suggestion), hint.reason) else null
            } else {
                val suggs = lastSpellingResult.suggestionsByWord[word].orEmpty()
                SpellingHelp(range, word, suggs, null)
            }
        }
    }

    fun currentAuthor(): GitAuthor? {
        val n = authorName.trim()
        if (n.isEmpty()) return null
        return GitAuthor(n, authorEmail.trim().ifEmpty { "zadur@local" })
    }

    fun currentSigner() = if (signingEnabled) secrets.getOrCreateSigner() else null

    fun devicePublicKey(): SshPublicKey = secrets.getOrCreateSigner().publicKey

    fun log(line: String) {
        val stamp = LocalTime.now().format(DateTimeFormatter.ofPattern("HH:mm:ss"))
        protocolLog.add(0, "$stamp  $line")
        if (protocolLog.size > 100) protocolLog.removeAt(protocolLog.lastIndex)
    }

    fun showStatus(msg: String, autoClearMs: Long = 3500L) {
        statusMessage = msg
        statusClearJob?.cancel()
        if (msg.isNotEmpty() && autoClearMs > 0) {
            statusClearJob = viewModelScope.launch {
                delay(autoClearMs)
                if (statusMessage == msg) statusMessage = ""
            }
        }
    }

    // ---- Preferences updates ----

    fun updateAuthor(name: String, email: String) {
        authorName = name
        authorEmail = email
        prefs.authorName = name
        prefs.authorEmail = email
        viewModelScope.launch { applyCommentAuthorToEditor() }
    }

    fun updateCheckSpelling(enabled: Boolean) {
        checkSpelling = enabled
        prefs.checkSpelling = enabled
        if (enabled) scheduleSpellingCheck(0L)
        else viewModelScope.launch { editor.setMisspellings(emptyList(), emptyList()) }
    }

    fun updateSyncsByItself(enabled: Boolean) {
        syncsByItself = enabled
        prefs.syncsByItself = enabled
    }

    fun updateSigningEnabled(enabled: Boolean) {
        signingEnabled = enabled
        prefs.signingEnabled = enabled
        if (enabled) secrets.getOrCreateSigner()
        refreshProofSummary()
    }

    fun updateTimestampsEnabled(enabled: Boolean) {
        timestampsEnabled = enabled
        prefs.timestampsEnabled = enabled
        refreshProofSummary()
    }

    fun updateTextScale(scale: Float) {
        val clamped = scale.coerceIn(0.8f, 2.0f)
        textScale = clamped
        prefs.textScale = clamped
    }

    fun stepTextScale(delta: Float) = updateTextScale(textScale + delta)

    fun updateDailyWordGoal(goal: Int) {
        dailyWordGoal = goal.coerceAtLeast(0)
        prefs.dailyWordGoal = dailyWordGoal
    }

    fun updateThemeMode(mode: ThemeMode) {
        themeMode = mode
        prefs.themeMode = mode
    }

    fun updateBackupSettings(autoEnabled: Boolean, keepCount: Int) {
        autoBackupEnabled = autoEnabled
        backupKeepCount = keepCount.coerceIn(1, 50)
        prefs.autoBackupEnabled = autoBackupEnabled
        prefs.backupKeepCount = backupKeepCount
    }

    fun setBackupFolderUri(uri: String?) {
        backupTreeUri = uri
        prefs.backupTreeUri = uri
    }

    // ---- Library ----

    fun refreshLibrary() {
        viewModelScope.launch {
            localBooks = withContext(Dispatchers.IO) { MobileBook.scanLibrary(booksDir) }
        }
    }

    fun createBook(title: String, language: String = "de") {
        val trimmed = title.trim()
        if (trimmed.isEmpty()) return
        viewModelScope.launch {
            busy = true
            try {
                val dir = MobileBook.uniqueBookDir(booksDir, trimmed)
                val book = MobileBook.create(dir, trimmed, authorName.trim(), language, ::currentAuthor, ::currentSigner)
                book.close()
                refreshLibrary()
                openBook(dir)
                log("Buch „$trimmed“ angelegt")
            } catch (e: Exception) {
                showStatus("Fehler beim Anlegen: ${e.message}", 5000)
            } finally {
                busy = false
            }
        }
    }

    fun restoreSampleBook() {
        viewModelScope.launch {
            busy = true
            try {
                val dir = MobileBook.uniqueBookDir(booksDir, SampleBook.TITLE)
                SampleBook.create(dir, ::currentAuthor, ::currentSigner).close()
                refreshLibrary()
                showStatus("Beispielbuch „${SampleBook.TITLE}“ angelegt")
            } catch (e: Exception) {
                showStatus("Fehler: ${e.message}", 5000)
            } finally {
                busy = false
            }
        }
    }

    fun deleteLocalBook(dir: File) {
        viewModelScope.launch {
            if (openBookDir == dir) closeBook()
            withContext(Dispatchers.IO) { dir.deleteRecursively() }
            refreshLibrary()
            showStatus("Buch gelöscht")
        }
    }

    fun setBookCover(bookDir: File, sourceFile: File) {
        viewModelScope.launch {
            try {
                val ext = sourceFile.extension.lowercase().takeIf { it in setOf("jpg", "jpeg", "png") } ?: "jpg"
                val sanitized = ImageSanitizer.sanitizePhotoToJpeg(sourceFile)
                val targetName = if (ext == "png" && sanitized == null) "cover.png" else "cover.jpg"
                withContext(Dispatchers.IO) {
                    val dst = File(bookDir, targetName)
                    if (sanitized != null) dst.writeBytes(sanitized) else sourceFile.copyTo(dst, overwrite = true)
                    val mFile = File(bookDir, Manifest.FILE_NAME)
                    val m = Manifest.parse(mFile.readText(Charsets.UTF_8)).copy(cover = targetName)
                    mFile.writeText(m.yaml(), Charsets.UTF_8)
                }
                if (openBookDir == bookDir) {
                    currentBook?.reloadManifest()
                    manifest = currentBook?.manifest
                }
                refreshLibrary()
                showStatus("Titelbild aktualisiert")
            } catch (e: Exception) {
                showStatus("Titelbild fehlgeschlagen: ${e.message}", 5000)
            }
        }
    }

    fun removeBookCover(bookDir: File) {
        viewModelScope.launch {
            withContext(Dispatchers.IO) {
                val mFile = File(bookDir, Manifest.FILE_NAME)
                val m = Manifest.parse(mFile.readText(Charsets.UTF_8))
                m.cover?.let { File(bookDir, it).delete() }
                mFile.writeText(m.copy(cover = null).yaml(), Charsets.UTF_8)
            }
            if (openBookDir == bookDir) {
                currentBook?.reloadManifest()
                manifest = currentBook?.manifest
            }
            refreshLibrary()
            showStatus("Titelbild entfernt")
        }
    }

    // ---- Opening / closing books ----

    fun openBook(dir: File, openFirstScene: Boolean = false) {
        viewModelScope.launch {
            busy = true
            try {
                flushOpenSceneToDisk()
                currentBook?.close()
                val book = withContext(Dispatchers.IO) {
                    MobileBook.open(dir, ::currentAuthor, ::currentSigner)
                }
                currentBook = book
                openBookDir = dir
                ignoredWordsSession.clear()
                activeMinutesCount = 0
                lastActivityMinute = -1L
                searchActive = false
                searchQuery = ""
                bookSearch = BookSearch()
                currentMatchIndex = null
                selectedSceneId = null
                loadedSceneId = null
                sceneDirty = false

                reloadBookUi()
                if (openFirstScene) {
                    val firstId = book.manifest.sceneIds.firstOrNull() ?: book.manifest.textIds.firstOrNull()
                    if (firstId != null) selectScene(firstId)
                }
                startSnapshotTimer()
                if (syncsByItself && hasServer) {
                    quietSyncOnOpen()
                }
                maybeAutoBackup()
                log("Buch „${book.manifest.title}“ geöffnet")
            } catch (e: Exception) {
                showStatus("Buch konnte nicht geöffnet werden: ${e.message}", 5000)
            } finally {
                busy = false
            }
        }
    }

    fun closeBook() {
        viewModelScope.launch {
            val book = currentBook ?: return@launch
            snapshotTimerJob?.cancel()
            flushOpenSceneToDisk()
            try {
                val snap = book.versions.snapshot(prefs.deviceId, authorName.ifBlank { "Zadur" })
                if (snap != null) log("Schnappschuss beim Schließen")
            } catch (_: Exception) {
            }
            if (syncsByItself && hasServer) {
                quietPushOnly()
            }
            book.close()
            currentBook = null
            openBookDir = null
            bookTitle = null
            manifest = null
            selectedSceneId = null
            loadedSceneId = null
            sceneDirty = false
            contents = BookContentsUi()
            activeSheet = ActiveSheet.NONE
            refreshLibrary()
        }
    }

    fun onAppBackgrounded() {
        val book = currentBook ?: return
        viewModelScope.launch {
            flushOpenSceneToDisk()
            try {
                val snap = book.versions.snapshot(prefs.deviceId, authorName.ifBlank { "Zadur" })
                if (snap != null) log("Schnappschuss im Hintergrund")
            } catch (_: Exception) {
            }
            if (syncsByItself && hasServer) {
                quietPushOnly()
            }
        }
    }

    fun onAppResumed() {
        if (currentBook != null && syncsByItself && hasServer) {
            viewModelScope.launch { quietSyncOnOpen() }
        }
    }

    private fun startSnapshotTimer() {
        snapshotTimerJob?.cancel()
        snapshotTimerJob = viewModelScope.launch {
            while (isActive) {
                delay(10 * 60 * 1000L)
                val book = currentBook ?: break
                flushOpenSceneToDisk()
                try {
                    val snap = book.versions.snapshot(prefs.deviceId, authorName.ifBlank { "Zadur" })
                    if (snap != null) log("Automatischer Schnappschuss")
                } catch (_: Exception) {
                }
            }
        }
    }

    suspend fun reloadBookUi() {
        val book = currentBook ?: return
        val m = withContext(Dispatchers.IO) { book.reloadManifest() }
        manifest = m
        bookTitle = m.title

        val built = withContext(Dispatchers.IO) {
            fun makeSceneRow(id: String): SceneRow {
                val s = book.readScene(id)
                return SceneRow(id, s.displayTitle, TextStats.words(s.body), s.status)
            }
            val frontRows = m.front.map { PageRow(it.sceneId, it.pageKind, makeSceneRow(it.sceneId)) }
            val backRows = m.back.map { PageRow(it.sceneId, it.pageKind, makeSceneRow(it.sceneId)) }
            val chapterRows = mutableListOf<ChapterRow>()
            for (node in m.structure) {
                when (node) {
                    is StructureNode.ChapterNode -> {
                        chapterRows.add(ChapterRow(node.chapter.id, node.chapter.title, null, node.chapter.sceneIds.map(::makeSceneRow)))
                    }
                    is StructureNode.PartNode -> {
                        node.part.chapters.forEachIndexed { idx, ch ->
                            chapterRows.add(
                                ChapterRow(
                                    ch.id,
                                    ch.title,
                                    if (idx == 0) node.part.title else null,
                                    ch.sceneIds.map(::makeSceneRow)
                                )
                            )
                        }
                    }
                }
            }
            val unplaced = book.unplacedSceneIds().map(::makeSceneRow)
            BookContentsUi(frontRows, chapterRows, backRows, unplaced)
        }
        contents = built
        totalWords = built.chapters.sumOf { ch -> ch.scenes.sumOf { it.words } }

        val curBranch = book.versions.currentBranch()
        currentBranchRef = curBranch
        branchName = book.versions.displayName(curBranch)
        isOnExperiment = curBranch != book.versions.mainBranch()

        val remote = book.engine.remoteUrl()
        hasServer = !remote.isNullOrBlank()
        serverAddress = remote

        wikiEntries = withContext(Dispatchers.IO) { book.wiki.entries() }
        feedbackEntries = withContext(Dispatchers.IO) { book.feedback.entries() }
        openFeedbackCount = feedbackEntries.count { !it.isDone }
        isOwnBook = CriticMarkup.OwnBookMark.isSet(book.bookDir)
        bookSignersList = withContext(Dispatchers.IO) { book.signers.all() }

        editor.applyBookSettings(m.quoteStyle.rawValue, m.language)
        editor.setWikiTerms(wikiEntries)
        applyCommentAuthorToEditor()
        refreshProofSummary()
    }

    private suspend fun applyCommentAuthorToEditor() {
        val m = manifest ?: return
        val author = if (isOwnBook) null else CriticMarkup.commentAuthor(authorName, m.authors)
        editor.setCommentAuthor(author)
    }

    // ---- Scene editing ----

    private suspend fun loadSceneIntoEditor(sceneId: String, body: String): Boolean {
        loadedSceneId = null
        sceneDirty = false
        val ok = editor.load(body)
        if (ok && selectedSceneId == sceneId) {
            loadedSceneId = sceneId
        }
        return ok
    }

    fun selectScene(sceneId: String?, highlightRange: Utf16Range? = null) {
        viewModelScope.launch {
            selectSceneSuspend(sceneId, highlightRange)
        }
    }

    private suspend fun selectSceneSuspend(sceneId: String?, highlightRange: Utf16Range? = null) {
        flushOpenSceneToDisk()
        loadedSceneId = null
        sceneDirty = false
        selectedSceneId = sceneId
        val book = currentBook ?: return
        if (sceneId == null) return
        val scene = withContext(Dispatchers.IO) { book.readScene(sceneId) }
        editor.applyBookSettings(book.manifest.quoteStyle.rawValue, book.manifest.language)
        editor.setWikiTerms(wikiEntries)
        applyCommentAuthorToEditor()
        val ok = loadSceneIntoEditor(sceneId, scene.body)
        if (!ok) {
            log("Editor konnte Szene „${scene.displayTitle}“ nicht laden")
            return
        }
        if (highlightRange != null) {
            viewModelScope.launch { editor.showTemporarily(highlightRange.from, highlightRange.to, focus = false) }
        }
        if (searchActive && searchQuery.isNotEmpty()) {
            val sceneRanges = bookSearch.indicesIn(sceneId).map { bookSearch.matches[it].range }
            val localIdx = currentMatchIndex?.let { globalIdx ->
                bookSearch.indicesIn(sceneId).indexOf(globalIdx).takeIf { it >= 0 }
            }
            editor.setSearchMatches(sceneRanges, localIdx)
        }
        scheduleSpellingCheck(150L)
    }

    private fun scheduleSaveScene() {
        saveDebounceJob?.cancel()
        saveDebounceJob = viewModelScope.launch {
            delay(600L)
            flushOpenSceneToDisk()
        }
    }

    suspend fun flushOpenSceneToDisk() {
        saveDebounceJob?.cancel()
        val book = currentBook ?: return
        val sid = loadedSceneId ?: return
        if (!sceneDirty || !editor.isReady) return
        try {
            val text = editor.getText() ?: return
            withContext(Dispatchers.IO) { book.writeSceneBody(sid, text) }
            sceneDirty = false
            updateLiveSceneWordCount(sid, TextStats.words(text))
        } catch (_: Exception) {
        }
    }

    private fun updateLiveSceneWordCount(sceneId: String, words: Int) {
        val cur = contents
        var changed = false
        val newChapters = cur.chapters.map { ch ->
            ch.copy(scenes = ch.scenes.map { s ->
                if (s.id == sceneId && s.words != words) {
                    changed = true
                    s.copy(words = words)
                } else s
            })
        }
        val newFront = cur.front.map { p ->
            if (p.id == sceneId && p.scene.words != words) {
                changed = true
                p.copy(scene = p.scene.copy(words = words))
            } else p
        }
        val newBack = cur.back.map { p ->
            if (p.id == sceneId && p.scene.words != words) {
                changed = true
                p.copy(scene = p.scene.copy(words = words))
            } else p
        }
        if (changed) {
            contents = cur.copy(front = newFront, chapters = newChapters, back = newBack)
            totalWords = newChapters.sumOf { ch -> ch.scenes.sumOf { it.words } }
        }
    }

    // ---- Structure edits ----

    fun addScene(chapterId: String? = null, afterSceneId: String? = selectedSceneId) {
        val book = currentBook ?: return
        val targetChapter = chapterId
            ?: afterSceneId?.let { book.manifest.chapterContaining(it)?.id }
            ?: book.manifest.chapters.lastOrNull()?.id ?: return
        viewModelScope.launch {
            flushOpenSceneToDisk()
            val scene = withContext(Dispatchers.IO) { book.addScene(targetChapter, afterSceneId) }
            reloadBookUi()
            selectScene(scene.id)
        }
    }

    fun addChapter(title: String? = null, afterChapterId: String? = null) {
        val book = currentBook ?: return
        val after = afterChapterId ?: selectedSceneId?.let { book.manifest.chapterContaining(it)?.id }
        viewModelScope.launch {
            flushOpenSceneToDisk()
            val ch = withContext(Dispatchers.IO) { book.addChapter(title, after) }
            reloadBookUi()
            ch.sceneIds.firstOrNull()?.let { selectScene(it) }
        }
    }

    fun addBookPage(kind: PageKind) {
        val book = currentBook ?: return
        viewModelScope.launch {
            flushOpenSceneToDisk()
            val page = withContext(Dispatchers.IO) { book.addPage(kind) }
            reloadBookUi()
            selectScene(page.sceneId)
        }
    }

    fun renameScene(sceneId: String, newTitle: String) {
        val book = currentBook ?: return
        viewModelScope.launch {
            flushOpenSceneToDisk()
            withContext(Dispatchers.IO) {
                val scene = book.readScene(sceneId).withTitle(newTitle.trim().ifEmpty { null })
                book.writeScene(scene)
            }
            reloadBookUi()
        }
    }

    fun renameChapter(chapterId: String, newTitle: String) {
        val book = currentBook ?: return
        val trimmed = newTitle.trim()
        if (trimmed.isEmpty()) return
        viewModelScope.launch {
            withContext(Dispatchers.IO) {
                book.updateManifest { m -> m.updateChapter(chapterId) { it.copy(title = trimmed) } }
            }
            reloadBookUi()
        }
    }

    fun moveSceneToChapter(sceneId: String, targetChapterId: String) {
        val book = currentBook ?: return
        viewModelScope.launch {
            withContext(Dispatchers.IO) {
                book.updateManifest { it.moveScene(sceneId, targetChapterId, Int.MAX_VALUE) }
            }
            reloadBookUi()
        }
    }

    fun shiftSceneOrder(sceneId: String, chapterId: String, delta: Int) {
        val book = currentBook ?: return
        viewModelScope.launch {
            withContext(Dispatchers.IO) {
                val ids = book.manifest.chapterById(chapterId)?.sceneIds ?: return@withContext
                val idx = ids.indexOf(sceneId)
                val target = idx + delta
                if (idx >= 0 && target in ids.indices) {
                    book.updateManifest { it.moveScene(sceneId, chapterId, target) }
                }
            }
            reloadBookUi()
        }
    }

    fun shiftChapterOrder(chapterId: String, delta: Int) {
        val book = currentBook ?: return
        viewModelScope.launch {
            withContext(Dispatchers.IO) {
                book.updateManifest { it.moveStructureNode(chapterId, delta) }
            }
            reloadBookUi()
        }
    }

    fun dissolveChapter(chapterId: String) {
        val book = currentBook ?: return
        viewModelScope.launch {
            withContext(Dispatchers.IO) {
                book.updateManifest { it.removeChapter(chapterId) }
            }
            reloadBookUi()
        }
    }

    fun deleteScene(sceneId: String) {
        val book = currentBook ?: return
        viewModelScope.launch {
            if (selectedSceneId == sceneId) {
                saveDebounceJob?.cancel()
                selectedSceneId = null
                loadedSceneId = null
                sceneDirty = false
            }
            withContext(Dispatchers.IO) { book.deleteScene(sceneId) }
            reloadBookUi()
        }
    }

    fun setPageKind(sceneId: String, kind: PageKind) {
        val book = currentBook ?: return
        viewModelScope.launch {
            withContext(Dispatchers.IO) { book.updateManifest { it.setPageKind(kind, sceneId) } }
            reloadBookUi()
        }
    }

    fun convertSceneToPage(sceneId: String, kind: PageKind) {
        val book = currentBook ?: return
        viewModelScope.launch {
            withContext(Dispatchers.IO) { book.updateManifest { it.insertPage(de.zadur.core.model.BookPage(kind, sceneId)) } }
            reloadBookUi()
        }
    }

    fun movePage(sceneId: String, delta: Int) {
        val book = currentBook ?: return
        viewModelScope.launch {
            withContext(Dispatchers.IO) { book.updateManifest { it.movePage(sceneId, delta) } }
            reloadBookUi()
        }
    }

    // ---- Versions, Snapshots & Sync ----

    fun saveVersion(customSubject: String? = null) {
        val book = currentBook ?: return
        viewModelScope.launch {
            busy = true
            try {
                flushOpenSceneToDisk()
                val mins = activeMinutesCount.takeIf { it > 0 }
                val commit = book.saveVersion(activeMinutes = mins, customSubject = customSubject)
                if (commit == null) {
                    showStatus("Keine neuen Änderungen zum Sichern")
                } else {
                    activeMinutesCount = 0
                    showStatus("Version gesichert")
                    log("Version ${commit.take(7)} gesichert")
                    if (timestampsEnabled) {
                        book.stamps().queueVersion(commit)
                        launch { processStampsInternal() }
                    }
                    if (syncsByItself && hasServer) {
                        launch { quietPushOnly() }
                    }
                    launch { maybeAutoBackup() }
                }
                reloadBookUi()
            } catch (e: Exception) {
                showStatus("Sichern fehlgeschlagen: ${e.message}", 5000)
            } finally {
                busy = false
            }
        }
    }

    fun openServerSheet(task: ServerTask) {
        serverTask = task
        serverInputAddress = if (task == ServerTask.CHANGE_ADDRESS) serverAddress.orEmpty() else ""
        prefillLoginFor(serverInputAddress)
    }

    fun prefillLoginFor(url: String) {
        val srv = JGitEngine.serverKey(url) ?: return
        val saved = secrets.getLogin(srv)
        if (saved != null) {
            loginNameInput = saved.username
            loginPasswordInput = saved.password
        }
    }

    fun cloneBookFromServer() {
        val url = serverInputAddress.trim()
        if (url.isEmpty()) return
        viewModelScope.launch {
            busy = true
            try {
                val srv = JGitEngine.serverKey(url)
                val login = typedOrSavedLogin(url)
                val name = url.substringAfterLast('/').removeSuffix(".git").ifBlank { "Buch" }
                val targetDir = MobileBook.uniqueBookDir(booksDir, name)
                val engine = JGitEngine.clone(url, targetDir, login)
                engine.close()
                if (srv != null && login != null) secrets.saveLogin(srv, login)
                ServerTrust.store.trust(url)
                serverTask = null
                refreshLibrary()
                openBook(targetDir)
                showStatus("Buch vom Server geladen")
            } catch (e: UntrustedCertificateException) {
                certRetryAction = { cloneBookFromServer() }
                untrustedCert = e
            } catch (e: HttpAuthRequiredException) {
                showStatus("Anmeldung fehlgeschlagen – Name oder Token prüfen", 5000)
            } catch (e: Exception) {
                showStatus("Laden fehlgeschlagen: ${e.message}", 5000)
            } finally {
                busy = false
            }
        }
    }

    fun connectBookToServer() {
        val book = currentBook ?: return
        val url = serverInputAddress.trim()
        if (url.isEmpty()) return
        viewModelScope.launch {
            busy = true
            try {
                flushOpenSceneToDisk()
                book.saveVersion()
                val login = typedOrSavedLogin(url)
                val srv = JGitEngine.serverKey(url)
                book.engine.setRemoteUrl(url)
                ServerTrust.store.trust(url)
                val specs = book.versions.pushSpecs("origin", prefs.deviceId, BookVersions.SYNCED_NOTES)
                book.engine.push(specs.ifEmpty { listOf("refs/heads/${book.versions.currentBranch()}:refs/heads/${book.versions.currentBranch()}") }, login = login)
                if (srv != null && login != null) secrets.saveLogin(srv, login)
                serverTask = null
                reloadBookUi()
                serverNote = "abgeglichen um ${nowTime()}"
                showStatus("Mit Server verbunden und gesendet")
            } catch (e: UntrustedCertificateException) {
                certRetryAction = { connectBookToServer() }
                untrustedCert = e
            } catch (e: HttpAuthRequiredException) {
                showStatus("Anmeldung fehlgeschlagen – Name oder Token prüfen", 5000)
            } catch (e: Exception) {
                showStatus("Verbinden fehlgeschlagen: ${e.message}", 5000)
            } finally {
                busy = false
            }
        }
    }

    fun changeServerAddress() {
        val book = currentBook ?: return
        val url = serverInputAddress.trim()
        if (url.isEmpty()) return
        viewModelScope.launch {
            busy = true
            try {
                val login = typedOrSavedLogin(url)
                val srv = JGitEngine.serverKey(url)
                book.engine.listRemoteRefs(url, login)
                if (srv != null && login != null) secrets.saveLogin(srv, login)
                book.engine.setRemoteUrl(url)
                ServerTrust.store.trust(url)
                serverTask = null
                reloadBookUi()
                sync(explicitLogin = login)
            } catch (e: UntrustedCertificateException) {
                certRetryAction = { changeServerAddress() }
                untrustedCert = e
            } catch (e: Exception) {
                showStatus("Server nicht erreichbar: ${e.message}", 5000)
            } finally {
                busy = false
            }
        }
    }

    fun trustPendingServerAndSync() {
        val addr = unknownServerToConfirm ?: return
        ServerTrust.store.trust(addr)
        unknownServerToConfirm = null
        sync()
    }

    fun acceptUntrustedCertificate() {
        val ex = untrustedCert ?: return
        ServerCertificates.agree(ex.certificate, ex.server)
        untrustedCert = null
        val retry = certRetryAction
        certRetryAction = null
        if (retry != null) viewModelScope.launch { retry() }
    }

    fun sync(explicitLogin: HttpLogin? = null) {
        val book = currentBook ?: return
        val addr = serverAddress
        if (addr.isNullOrBlank()) {
            openServerSheet(ServerTask.CONNECT)
            return
        }
        if (!ServerTrust.store.isTrusted(addr)) {
            unknownServerToConfirm = addr
            return
        }
        viewModelScope.launch {
            busy = true
            editorLocked = true
            try {
                flushOpenSceneToDisk()
                book.saveVersion(activeMinutes = activeMinutesCount.takeIf { it > 0 })
                activeMinutesCount = 0

                val srv = JGitEngine.serverKey(addr)
                val login = explicitLogin ?: srv?.let { secrets.getLogin(it) }
                book.engine.fetch("origin", login)
                if (srv != null && explicitLogin != null) secrets.saveLogin(srv, explicitLogin)
                loginRequest = null

                val main = book.versions.mainBranch()
                val cur = book.versions.currentBranch()
                val tracking = "refs/remotes/origin/$main"
                val hasTracking = book.engine.resolve(tracking) != null

                if (hasTracking && cur == main) {
                    when (book.versions.relation("refs/heads/$main", tracking)) {
                        is BookVersions.Relation.Behind -> {
                            val remoteTip = book.engine.resolve(tracking)!!
                            book.engine.fastForward(remoteTip)
                            log("Fast-Forward auf Serverstand ${remoteTip.take(7)}")
                        }
                        BookVersions.Relation.Diverged -> {
                            val merge = book.engine.inMemoryMerge("HEAD", tracking, deviceName, "Server")
                            if (!merge.hasConflicts) {
                                val tip = book.engine.resolve(tracking)!!
                                book.engine.applyResolvedMerge(
                                    merge = merge,
                                    decisions = MergeDecisions(),
                                    commitMessageBuilder = { w -> VersionMessage.merged("origin/$main", tip, w) },
                                    fallbackName = authorName.ifBlank { "Zadur" }
                                )
                                log("Automatisch mit dem Server zusammengeführt")
                            } else {
                                openMerge = OpenMergeState(
                                    title = "Mit dem Server zusammenführen",
                                    oursLabel = deviceName,
                                    theirsLabel = "Server",
                                    merge = merge,
                                    onApply = { decisions ->
                                        val tip = book.engine.resolve(tracking)!!
                                        book.engine.applyResolvedMerge(
                                            merge = merge,
                                            decisions = decisions,
                                            commitMessageBuilder = { w -> VersionMessage.merged("origin/$main", tip, w) },
                                            fallbackName = authorName.ifBlank { "Zadur" }
                                        )
                                        openMerge = null
                                        finishSyncAfterMerge(book, login)
                                    }
                                )
                                return@launch
                            }
                        }
                        else -> Unit
                    }
                }

                finishSyncAfterMerge(book, login)
            } catch (e: UntrustedCertificateException) {
                certRetryAction = { sync(explicitLogin) }
                untrustedCert = e
            } catch (e: HttpAuthRequiredException) {
                loginNameInput = secrets.getLogin(e.server)?.username.orEmpty()
                loginPasswordInput = ""
                loginRequest = LoginRequest(e.server) { entered -> sync(explicitLogin = entered) }
            } catch (e: Exception) {
                serverNote = "Server nicht erreichbar"
                showStatus("Abgleichen fehlgeschlagen: ${e.message}", 5000)
            } finally {
                editorLocked = false
                busy = false
            }
        }
    }

    private suspend fun finishSyncAfterMerge(book: MobileBook, login: HttpLogin?) {
        book.versions.mergeNotes("origin", authorName.ifBlank { "Zadur" })
        val expSync = book.versions.integrateExperiments("origin", book.versions.currentBranch()) { book.saveVersion() }
        val specs = book.versions.pushSpecs("origin", prefs.deviceId, BookVersions.SYNCED_NOTES)
        if (specs.isNotEmpty()) {
            book.engine.push(specs, "origin", login)
        }
        // Push local milestone/export tags that server doesn't have
        val remoteRefs = try { book.engine.listRemoteRefs(serverAddress!!, login) } catch (_: Exception) { emptyMap() }
        val tagSpecs = book.engine.references("refs/tags/")
            .filter { it !in remoteRefs }
            .map { "$it:$it" }
        if (tagSpecs.isNotEmpty()) {
            try { book.engine.push(tagSpecs, "origin", login) } catch (_: Exception) {}
        }

        reloadBookUi()
        selectedSceneId?.let { sid ->
            if (book.sceneFile(sid).isFile) {
                loadSceneIntoEditor(sid, withContext(Dispatchers.IO) { book.readScene(sid).body })
            }
        }
        serverTaskNote = null
        serverNote = "abgeglichen um ${nowTime()}"
        val warn = expSync.warnings.firstOrNull()
        showStatus(warn ?: "Abgeglichen")
    }

    private suspend fun quietSyncOnOpen() {
        val now = System.currentTimeMillis()
        if (now - lastQuietSyncMillis < 60_000L) return
        lastQuietSyncMillis = now
        val book = currentBook ?: return
        val addr = serverAddress ?: return
        if (!ServerTrust.store.isTrusted(addr)) {
            serverTaskNote = ServerTaskNote("Server bestätigen")
            return
        }
        try {
            val srv = JGitEngine.serverKey(addr)
            val login = srv?.let { secrets.getLogin(it) }
            book.engine.fetch("origin", login)
            val main = book.versions.mainBranch()
            val cur = book.versions.currentBranch()
            val tracking = "refs/remotes/origin/$main"
            if (book.engine.resolve(tracking) != null && cur == main) {
                when (book.versions.relation("refs/heads/$main", tracking)) {
                    is BookVersions.Relation.Behind -> {
                        if (book.engine.changedPaths().isEmpty() && activeSheet == ActiveSheet.NONE) {
                            editorLocked = true
                            try {
                                flushOpenSceneToDisk()
                                book.engine.fastForward(book.engine.resolve(tracking)!!)
                                reloadBookUi()
                                selectedSceneId?.let { sid ->
                                    loadSceneIntoEditor(sid, withContext(Dispatchers.IO) { book.readScene(sid).body })
                                }
                                serverNote = "abgeglichen um ${nowTime()}"
                            } finally {
                                editorLocked = false
                            }
                        } else {
                            serverTaskNote = ServerTaskNote("Neues vom Server holen")
                        }
                    }
                    BookVersions.Relation.Diverged -> {
                        serverTaskNote = ServerTaskNote("Mit dem Server zusammenführen", isConflict = true)
                    }
                    else -> {
                        quietPushOnly()
                    }
                }
            }
        } catch (_: UntrustedCertificateException) {
            serverTaskNote = ServerTaskNote("Zertifikat prüfen")
        } catch (_: HttpAuthRequiredException) {
            serverTaskNote = ServerTaskNote("Beim Server anmelden")
        } catch (_: Exception) {
            serverNote = "Server nicht erreichbar"
        }
    }

    private suspend fun quietPushOnly() {
        val book = currentBook ?: return
        val addr = serverAddress ?: return
        if (!ServerTrust.store.isTrusted(addr)) return
        try {
            val login = JGitEngine.serverKey(addr)?.let { secrets.getLogin(it) }
            val specs = book.versions.pushSpecs("origin", prefs.deviceId, BookVersions.SYNCED_NOTES)
            if (specs.isNotEmpty()) {
                book.engine.push(specs, "origin", login)
                serverNote = "abgeglichen um ${nowTime()}"
            }
        } catch (_: Exception) {
        }
    }

    private fun typedOrSavedLogin(url: String): HttpLogin? {
        if (loginNameInput.isNotBlank() || loginPasswordInput.isNotBlank()) {
            return HttpLogin(loginNameInput.trim(), loginPasswordInput)
        }
        return JGitEngine.serverKey(url)?.let { secrets.getLogin(it) }
    }

    // ---- Wiki ----

    fun openWiki(entryId: String? = null) {
        selectedWikiEntryId = entryId
        activeSheet = ActiveSheet.WIKI
    }

    fun createWikiEntry(title: String, kind: WikiKind) {
        val book = currentBook ?: return
        val trimmed = title.trim()
        if (trimmed.isEmpty()) return
        viewModelScope.launch {
            val existing = wikiEntries.firstOrNull { it.title.equals(trimmed, ignoreCase = true) }
            if (existing != null) {
                selectedWikiEntryId = existing.id
                activeSheet = ActiveSheet.WIKI
                return@launch
            }
            val created = withContext(Dispatchers.IO) { book.wiki.create(trimmed, kind) }
            wikiEntries = withContext(Dispatchers.IO) { book.wiki.entries() }
            editor.setWikiTerms(wikiEntries)
            selectedWikiEntryId = created.id
            activeSheet = ActiveSheet.WIKI
        }
    }

    fun saveWikiEntry(entry: WikiEntry) {
        val book = currentBook ?: return
        viewModelScope.launch {
            withContext(Dispatchers.IO) { book.wiki.save(entry) }
            wikiEntries = withContext(Dispatchers.IO) { book.wiki.entries() }
            editor.setWikiTerms(wikiEntries)
        }
    }

    fun deleteWikiEntry(entry: WikiEntry) {
        val book = currentBook ?: return
        viewModelScope.launch {
            withContext(Dispatchers.IO) { book.wiki.delete(entry) }
            wikiEntries = withContext(Dispatchers.IO) { book.wiki.entries() }
            editor.setWikiTerms(wikiEntries)
            if (selectedWikiEntryId == entry.id) selectedWikiEntryId = null
        }
    }

    fun wikiAppearances(entry: WikiEntry): List<Triple<String, String, Int>> {
        val book = currentBook ?: return emptyList()
        val ids = book.manifest.textIds
        return book.wiki.appearances(entry, ids) { id -> book.readScene(id).body }
            .map { (id, count) -> Triple(id, book.readScene(id).displayTitle, count) }
    }

    fun jumpToWikiMention(entry: WikiEntry, sceneId: String) {
        val book = currentBook ?: return
        activeSheet = ActiveSheet.NONE
        viewModelScope.launch {
            val body = withContext(Dispatchers.IO) { book.readScene(sceneId).body }
            val mention = book.wiki.firstMention(entry, body)
            selectScene(sceneId, highlightRange = mention)
        }
    }

    // ---- Comments & TODOs ----

    fun openComments() {
        val book = currentBook ?: return
        viewModelScope.launch {
            flushOpenSceneToDisk()
            allNotes = withContext(Dispatchers.IO) {
                book.manifest.textIds.flatMap { id ->
                    val s = book.readScene(id)
                    CriticMarkup.notes(s.body, id, s.displayTitle)
                }
            }
            activeSheet = ActiveSheet.COMMENTS
        }
    }

    fun settleNote(note: NoteItem) {
        val book = currentBook ?: return
        viewModelScope.launch {
            if (note.sceneId == loadedSceneId) {
                val body = editor.getText() ?: return@launch
                val updated = CriticMarkup.removing(note, body)
                if (updated != null) {
                    editor.replaceRange(note.from, note.to, note.highlighted.orEmpty())
                    sceneDirty = true
                    flushOpenSceneToDisk()
                }
            } else {
                withContext(Dispatchers.IO) {
                    val s = book.readScene(note.sceneId)
                    val updated = CriticMarkup.removing(note, s.body) ?: return@withContext
                    book.writeScene(s.withBody(updated))
                }
            }
            openComments()
        }
    }

    fun jumpToNote(note: NoteItem) {
        activeSheet = ActiveSheet.NONE
        selectScene(note.sceneId, highlightRange = Utf16Range(note.from, note.to))
    }

    fun toggleOwnBook(own: Boolean) {
        val book = currentBook ?: return
        CriticMarkup.OwnBookMark.set(own, book.bookDir)
        isOwnBook = own
        viewModelScope.launch { applyCommentAuthorToEditor() }
    }

    // ---- Feedback Inbox ----

    fun openFeedback() {
        val book = currentBook ?: return
        viewModelScope.launch {
            feedbackEntries = withContext(Dispatchers.IO) { book.feedback.entries() }
            milestones = book.versions.milestones()
            activeSheet = ActiveSheet.FEEDBACK
        }
    }

    fun addFeedbackEntry(from: String, refersTo: String?, text: String, attachments: List<File> = emptyList(), wordComments: List<WordComment> = emptyList()) {
        val book = currentBook ?: return
        viewModelScope.launch {
            withContext(Dispatchers.IO) {
                book.feedback.add(
                    from = from.trim(),
                    refersTo = refersTo,
                    text = text,
                    attachmentFiles = attachments,
                    wordComments = wordComments,
                    sanitizePhoto = ImageSanitizer::sanitizePhotoToJpeg
                )
            }
            reloadBookUi()
            showStatus("Feedback gespeichert")
        }
    }

    fun importDocxFeedback(docxFile: File, refersTo: String?) {
        val book = currentBook ?: return
        viewModelScope.launch {
            try {
                val found = withContext(Dispatchers.IO) { WordDocument.comments(docxFile) }
                val comments = found.map { it.comment }
                val topAuthor = comments.groupingBy { it.author }.eachCount().maxByOrNull { it.value }?.key
                    ?.takeIf { it.isNotBlank() } ?: "Leser:in"
                val summary = if (comments.isEmpty()) {
                    "Word-Dokument ohne Kommentare importiert."
                } else {
                    "${comments.size} Kommentare aus „${docxFile.name}“ importiert."
                }
                withContext(Dispatchers.IO) {
                    book.feedback.add(
                        from = topAuthor,
                        refersTo = refersTo,
                        text = summary,
                        attachmentFiles = listOf(docxFile),
                        wordComments = comments
                    )
                }
                reloadBookUi()
                showStatus("${comments.size} Word-Kommentare importiert")
            } catch (e: Exception) {
                showStatus("Word-Import fehlgeschlagen: ${e.message}", 5000)
            }
        }
    }

    fun toggleFeedbackDone(entry: FeedbackEntry) {
        val book = currentBook ?: return
        viewModelScope.launch {
            withContext(Dispatchers.IO) { book.feedback.save(entry.copy(isDone = !entry.isDone)) }
            reloadBookUi()
        }
    }

    fun deleteFeedbackEntry(entry: FeedbackEntry) {
        val book = currentBook ?: return
        viewModelScope.launch {
            withContext(Dispatchers.IO) { book.feedback.delete(entry) }
            reloadBookUi()
        }
    }

    fun placeFeedbackComments(entry: FeedbackEntry, indices: List<Int>) {
        val book = currentBook ?: return
        viewModelScope.launch {
            flushOpenSceneToDisk()
            if (indices.size > 1) {
                book.versions.snapshot(prefs.deviceId, authorName.ifBlank { "Zadur" })
            }
            val placement = withContext(Dispatchers.IO) {
                val surr = book.feedback.surroundings(entry)
                val texts = book.manifest.textIds.map { it to book.readScene(it).body }
                CommentPlacement(indices, entry, surr, texts)
            }
            for ((sid, newText) in placement.texts) {
                if (sid == loadedSceneId) {
                    editor.changeMinimal(newText)
                    sceneDirty = true
                    flushOpenSceneToDisk()
                } else {
                    withContext(Dispatchers.IO) { book.writeSceneBody(sid, newText) }
                }
            }
            if (placement.placed.isNotEmpty()) {
                withContext(Dispatchers.IO) { book.feedback.markPlaced(placement.placed, entry) }
            }
            reloadBookUi()
            val last = placement.last
            if (last != null) {
                selectScene(last.first, highlightRange = last.second)
            }
            val msg = buildString {
                append("${placement.placed.size} Kommentar(e) eingefügt")
                if (placement.missing.isNotEmpty()) append(" · ${placement.missing.size} Stelle(n) nicht mehr gefunden")
            }
            showStatus(msg)
        }
    }

    // ---- Verlauf / History ----

    fun openVerlauf() {
        val book = currentBook ?: return
        viewModelScope.launch {
            flushOpenSceneToDisk()
            val sid = selectedSceneId
            sceneHistory = if (sid != null) {
                book.versions.history(sid, device = prefs.deviceId, limit = 100)
            } else emptyList()

            val commits = book.engine.log("HEAD", limit = 100)
            val knownKeys = book.signers.all().map { it.key }
            val sigs = book.engine.signatures(commits.map { it.hash }, knownKeys)
            val stamps = book.stamps().all()
            val ms = book.versions.milestones()
            allStamps = stamps
            milestones = ms
            bookVersionEntries = commits.map { c ->
                BookVersionEntry(
                    commit = c,
                    signature = sigs[c.hash] ?: SignatureInfo.UNSIGNED,
                    stamps = stamps[c.hash].orEmpty(),
                    milestones = ms.filter { it.commit == c.hash }
                )
            }
            activeSheet = ActiveSheet.VERLAUF
        }
    }

    suspend fun loadVersionText(version: SceneVersion): String =
        currentBook?.versions?.text(version).orEmpty()

    suspend fun currentOpenSceneText(): String {
        val sid = selectedSceneId ?: return ""
        return (if (loadedSceneId == sid && editor.isReady) editor.getText() else null)
            ?: currentBook?.readScene(sid)?.body.orEmpty()
    }

    fun restoreSceneVersion(version: SceneVersion) {
        val book = currentBook ?: return
        viewModelScope.launch {
            flushOpenSceneToDisk()
            book.versions.snapshot(prefs.deviceId, authorName.ifBlank { "Zadur" })
            val older = book.versions.text(version) ?: return@launch
            editor.replaceText(older)
            if (loadedSceneId != null) sceneDirty = true
            flushOpenSceneToDisk()
            activeSheet = ActiveSheet.NONE
            showStatus("Fassung wiederhergestellt (rückgängig machbar)")
        }
    }

    // ---- Experiments & Milestones ----

    fun openExperiments() {
        val book = currentBook ?: return
        viewModelScope.launch {
            experiments = book.versions.experiments()
            milestones = book.versions.milestones()
            activeSheet = ActiveSheet.EXPERIMENTS
        }
    }

    fun startExperiment(name: String, carryChanges: Boolean) {
        val book = currentBook ?: return
        viewModelScope.launch {
            busy = true
            try {
                flushOpenSceneToDisk()
                book.versions.startExperiment(name, carryChanges) { book.saveVersion() }
                reloadBookUi()
                experiments = book.versions.experiments()
                showStatus("Experiment „$name“ gestartet")
            } catch (e: Exception) {
                showStatus("Fehler: ${e.message}", 5000)
            } finally {
                busy = false
            }
        }
    }

    fun switchVersion(branch: String) {
        val book = currentBook ?: return
        viewModelScope.launch {
            busy = true
            try {
                flushOpenSceneToDisk()
                book.versions.switchTo(branch) { book.saveVersion() }
                reloadBookUi()
                selectedSceneId?.let { sid ->
                    val target = if (book.manifest.hasText(sid)) sid else book.manifest.sceneIds.firstOrNull()
                    selectScene(target)
                }
                experiments = book.versions.experiments()
                showStatus("Gewechselt zu „$branchName“")
            } catch (e: Exception) {
                showStatus("Wechsel fehlgeschlagen: ${e.message}", 5000)
            } finally {
                busy = false
            }
        }
    }

    fun shelveExperiment(branch: String) {
        val book = currentBook ?: return
        viewModelScope.launch {
            busy = true
            try {
                flushOpenSceneToDisk()
                book.versions.shelve(branch) { book.saveVersion() }
                reloadBookUi()
                experiments = book.versions.experiments()
                showStatus("Experiment zurückgelegt")
            } catch (e: Exception) {
                showStatus("Fehler: ${e.message}", 5000)
            } finally {
                busy = false
            }
        }
    }

    fun unshelveExperiment(branch: String) {
        val book = currentBook ?: return
        viewModelScope.launch {
            busy = true
            try {
                book.versions.unshelve(branch)
                experiments = book.versions.experiments()
                showStatus("Experiment wieder hervorgeholt")
            } catch (e: Exception) {
                showStatus("Fehler: ${e.message}", 5000)
            } finally {
                busy = false
            }
        }
    }

    suspend fun loadExperimentChanges(branch: String): ExperimentChanges? =
        currentBook?.let {
            try {
                flushOpenSceneToDisk()
                if (branch == it.versions.currentBranch()) it.saveVersion()
                it.versions.changes(branch)
            } catch (_: Exception) {
                null
            }
        }

    fun adoptAllFromExperiment(exp: Experiment) {
        val book = currentBook ?: return
        viewModelScope.launch {
            busy = true
            try {
                flushOpenSceneToDisk()
                val main = book.versions.mainBranch()
                if (book.versions.currentBranch() != main) {
                    book.versions.switchTo(main) { book.saveVersion() }
                } else {
                    book.saveVersion()
                }
                val merge = book.engine.inMemoryMerge("HEAD", "refs/heads/${exp.branch}", BookVersions.MAIN_VERSION_NAME, exp.name)
                if (!merge.hasConflicts) {
                    book.engine.applyResolvedMerge(
                        merge = merge,
                        decisions = MergeDecisions(),
                        commitMessageBuilder = { w -> VersionMessage.adopted(exp.name, exp.branch, exp.tip, w) },
                        fallbackName = authorName.ifBlank { "Zadur" }
                    )
                    reloadBookUi()
                    selectedSceneId?.let { sid ->
                        if (book.sceneFile(sid).isFile) {
                            loadSceneIntoEditor(sid, withContext(Dispatchers.IO) { book.readScene(sid).body })
                        }
                    }
                    experiments = book.versions.experiments()
                    activeSheet = ActiveSheet.NONE
                    showStatus("Experiment „${exp.name}“ übernommen")
                } else {
                    activeSheet = ActiveSheet.NONE
                    openMerge = OpenMergeState(
                        title = "„${exp.name}“ übernehmen",
                        oursLabel = BookVersions.MAIN_VERSION_NAME,
                        theirsLabel = exp.name,
                        merge = merge,
                        onApply = { decisions ->
                            book.engine.applyResolvedMerge(
                                merge = merge,
                                decisions = decisions,
                                commitMessageBuilder = { w -> VersionMessage.adopted(exp.name, exp.branch, exp.tip, w) },
                                fallbackName = authorName.ifBlank { "Zadur" }
                            )
                            openMerge = null
                            reloadBookUi()
                            selectedSceneId?.let { sid ->
                                if (book.sceneFile(sid).isFile) {
                                    loadSceneIntoEditor(sid, withContext(Dispatchers.IO) { book.readScene(sid).body })
                                }
                            }
                            showStatus("Experiment „${exp.name}“ übernommen")
                        }
                    )
                }
            } catch (e: Exception) {
                showStatus("Übernahme fehlgeschlagen: ${e.message}", 5000)
            } finally {
                busy = false
            }
        }
    }

    fun adoptSelectedScenesFromExperiment(exp: Experiment, sceneIds: List<String>) {
        val book = currentBook ?: return
        if (sceneIds.isEmpty()) return
        viewModelScope.launch {
            busy = true
            try {
                flushOpenSceneToDisk()
                val main = book.versions.mainBranch()
                if (book.versions.currentBranch() != main) {
                    book.versions.switchTo(main) { book.saveVersion() }
                }
                val toAdopt = book.versions.scenesToAdopt(sceneIds, exp.branch)
                withContext(Dispatchers.IO) {
                    for ((id, bytes) in toAdopt.scenes) {
                        val file = book.sceneFile(id)
                        file.parentFile?.mkdirs()
                        file.writeBytes(bytes)
                        if (!book.manifest.hasText(id)) {
                            book.updateManifest { it.place(id, toAdopt.structure) }
                        }
                    }
                }
                book.saveVersion(customSubject = toAdopt.subject, extraTrailers = toAdopt.trailers)
                reloadBookUi()
                activeSheet = ActiveSheet.NONE
                showStatus("${toAdopt.scenes.size} Szene(n) übernommen")
            } catch (e: Exception) {
                showStatus("Übernahme fehlgeschlagen: ${e.message}", 5000)
            } finally {
                busy = false
            }
        }
    }

    fun createMilestone(name: String, note: String) {
        val book = currentBook ?: return
        viewModelScope.launch {
            busy = true
            try {
                flushOpenSceneToDisk()
                book.versions.setMilestone(name, note.ifBlank { null }, authorName.ifBlank { "Zadur" }) {
                    book.saveVersion()
                }
                milestones = book.versions.milestones()
                activeSheet = ActiveSheet.NONE
                showStatus("Meilenstein „$name“ gesetzt")
            } catch (e: Exception) {
                showStatus("Fehler: ${e.message}", 5000)
            } finally {
                busy = false
            }
        }
    }

    // ---- Scene / Chapter / Book Details ----

    fun openDetails(sceneId: String? = selectedSceneId, chapterId: String? = null) {
        val book = currentBook ?: return
        viewModelScope.launch {
            flushOpenSceneToDisk()
            val m = book.reloadManifest()
            val scene = sceneId?.let { withContext(Dispatchers.IO) { book.readScene(it) } }
            val ch = chapterId?.let { m.chapterById(it) } ?: sceneId?.let { m.chapterContaining(it) }
            val part = ch?.let { m.partContainingChapter(it.id) }
            val rows = if (scene != null) m.factRows(scene) else emptyList()
            val inherited = if (sceneId != null) {
                rows.mapNotNull { f -> m.inheritedFact(f.key, sceneId)?.let { f.key to it } }.toMap()
            } else emptyMap()
            detailsSnapshot = DetailsSnapshot(
                sceneId = sceneId,
                chapterId = ch?.id,
                partId = part?.id,
                scene = scene,
                chapter = ch,
                partTitle = part?.title,
                partFacts = part?.facts.orEmpty(),
                factRows = rows,
                inheritedFacts = inherited
            )
            activeSheet = ActiveSheet.DETAILS
        }
    }

    fun saveSceneDetails(sceneId: String, title: String, status: SceneStatus?, synopsis: String, facts: List<Fact>) {
        val book = currentBook ?: return
        viewModelScope.launch {
            withContext(Dispatchers.IO) {
                var s = book.readScene(sceneId)
                    .withTitle(title.trim().ifEmpty { null })
                    .withStatus(status)
                    .withSynopsis(synopsis.trim().ifEmpty { null })
                for (f in facts) {
                    s = book.manifest.setFact(f.key, f.value, s)
                }
                book.writeScene(s)
            }
            reloadBookUi()
            showStatus("Szenen-Details gespeichert")
        }
    }

    fun saveChapterAndPartDetails(chapterId: String?, chapterTitle: String, chapterFacts: List<Fact>, partId: String?, partFacts: List<Fact>) {
        val book = currentBook ?: return
        viewModelScope.launch {
            withContext(Dispatchers.IO) {
                book.updateManifest { orig ->
                    var m = orig
                    if (chapterId != null) {
                        m = m.updateChapter(chapterId) { ch ->
                            ch.copy(
                                title = chapterTitle.trim().ifEmpty { ch.title },
                                facts = chapterFacts.filter { it.key.isNotBlank() && it.value.isNotBlank() }
                            )
                        }
                    }
                    if (partId != null) {
                        m = m.updatePart(partId) { p ->
                            p.copy(facts = partFacts.filter { it.key.isNotBlank() && it.value.isNotBlank() })
                        }
                    }
                    m
                }
            }
            reloadBookUi()
            showStatus("Kapitel-Details gespeichert")
        }
    }

    fun updateBookDetails(
        title: String,
        authorsCsv: String,
        language: String,
        quotes: QuoteStyle,
        year: Int?,
        license: String?,
        rights: String?,
        factFields: List<String>,
        wordGoal: Int?
    ) {
        val book = currentBook ?: return
        viewModelScope.launch {
            withContext(Dispatchers.IO) {
                book.updateManifest { m ->
                    m.copy(
                        title = title.trim().ifEmpty { m.title },
                        authors = Manifest.listFromCsv(authorsCsv),
                        language = language.trim().ifEmpty { "de" },
                        quotes = quotes,
                        year = year,
                        license = license?.trim()?.ifEmpty { null },
                        rights = rights?.trim()?.ifEmpty { null },
                        wordGoal = wordGoal?.takeIf { it > 0 }
                    ).withFactFields(factFields.map { it.trim() }.filter { it.isNotEmpty() }.ifEmpty { Manifest.DEFAULT_FACT_FIELDS })
                }
            }
            reloadBookUi()
            refreshLibrary()
            showStatus("Buch-Details gespeichert")
        }
    }

    fun convertAllQuotesToStyle(style: QuoteStyle) {
        val book = currentBook ?: return
        viewModelScope.launch {
            flushOpenSceneToDisk()
            book.versions.snapshot(prefs.deviceId, authorName.ifBlank { "Zadur" })
            var totalChanges = 0
            for (id in book.manifest.textIds) {
                val scene = withContext(Dispatchers.IO) { book.readScene(id) }
                val converted = Typography.quotes(scene.body, style)
                if (converted != scene.body) {
                    totalChanges += Typography.changes(scene.body, converted)
                    if (id == loadedSceneId) {
                        editor.replaceText(converted)
                        sceneDirty = true
                        flushOpenSceneToDisk()
                    } else {
                        withContext(Dispatchers.IO) { book.writeSceneBody(id, converted) }
                    }
                }
            }
            showStatus(if (totalChanges > 0) "$totalChanges Anführungszeichen angeglichen" else "Alle Anführungszeichen passen bereits")
        }
    }

    // ---- Stats & Timeline ----

    fun openStats() {
        val book = currentBook ?: return
        viewModelScope.launch {
            flushOpenSceneToDisk()
            writingStats = book.versions.writingStats(WritingStats.wordCountsFile(book.bookDir))
            activeSheet = ActiveSheet.STATS
        }
    }

    fun setBookWordGoal(goal: Int?) {
        val book = currentBook ?: return
        viewModelScope.launch {
            withContext(Dispatchers.IO) { book.updateManifest { it.withWordGoal(goal) } }
            reloadBookUi()
        }
    }

    fun openTimeline() {
        val book = currentBook ?: return
        viewModelScope.launch {
            flushOpenSceneToDisk()
            timelineEntries = withContext(Dispatchers.IO) { book.manifest.timeline { book.readScene(it) } }
            activeSheet = ActiveSheet.TIMELINE
        }
    }

    // ---- Find & Replace ----

    fun updateSearch(query: String, caseSensitive: Boolean = searchCaseSensitive) {
        searchQuery = query
        searchCaseSensitive = caseSensitive
        val book = currentBook ?: return
        viewModelScope.launch {
            flushOpenSceneToDisk()
            val texts = withContext(Dispatchers.IO) {
                book.manifest.textIds.map { it to book.readScene(it).body }
            }
            val found = BookSearch.search(query, caseSensitive, texts)
            bookSearch = found
            val cur = found.indexIn(selectedSceneId, 0)
            currentMatchIndex = cur
            applySearchHighlightsToEditor()
        }
    }

    fun closeSearch() {
        searchActive = false
        searchQuery = ""
        bookSearch = BookSearch()
        currentMatchIndex = null
        viewModelScope.launch { editor.setSearchMatches(emptyList(), null) }
    }

    fun jumpToSearchMatch(index: Int) {
        val match = bookSearch.matches.getOrNull(index) ?: return
        currentMatchIndex = index
        viewModelScope.launch {
            if (match.sceneId != selectedSceneId) {
                selectScene(match.sceneId)
            }
            applySearchHighlightsToEditor()
            editor.reveal(match.range.from, match.range.to)
        }
    }

    fun stepSearchMatch(forward: Boolean) {
        val next = bookSearch.indexAfter(currentMatchIndex, selectedSceneId, forward) ?: return
        jumpToSearchMatch(next)
    }

    fun replaceCurrentMatch() {
        val idx = currentMatchIndex ?: return
        val match = bookSearch.matches.getOrNull(idx) ?: return
        viewModelScope.launch {
            if (match.sceneId != loadedSceneId) selectSceneSuspend(match.sceneId)
            if (loadedSceneId != match.sceneId) return@launch
            editor.replaceRange(match.range.from, match.range.to, replaceQuery)
            sceneDirty = true
            flushOpenSceneToDisk()
            updateSearch(searchQuery, searchCaseSensitive)
        }
    }

    fun replaceAllMatches() {
        val book = currentBook ?: return
        if (searchQuery.isEmpty() || bookSearch.matches.isEmpty()) return
        viewModelScope.launch {
            flushOpenSceneToDisk()
            book.versions.snapshot(prefs.deviceId, authorName.ifBlank { "Zadur" })
            var totalReplaced = 0
            var touchedScenes = 0
            for (id in book.manifest.textIds) {
                val body = (if (id == loadedSceneId) editor.getText() else null)
                    ?: withContext(Dispatchers.IO) { book.readScene(id).body }
                val ranges = de.zadur.core.model.TextSearch.ranges(searchQuery, body, searchCaseSensitive)
                if (ranges.isNotEmpty()) {
                    touchedScenes++
                    totalReplaced += ranges.size
                    if (id == loadedSceneId) {
                        editor.replaceRanges(ranges, replaceQuery)
                        sceneDirty = true
                        flushOpenSceneToDisk()
                    } else {
                        val replaced = SpellingReview.replacing(ranges, body, replaceQuery)
                        withContext(Dispatchers.IO) { book.writeSceneBody(id, replaced) }
                    }
                }
            }
            updateSearch(searchQuery, searchCaseSensitive)
            showStatus(BookSearch.replaced(totalReplaced, touchedScenes), 5000)
        }
    }

    private suspend fun applySearchHighlightsToEditor() {
        val sid = selectedSceneId ?: return
        val indices = bookSearch.indicesIn(sid)
        val ranges = indices.map { bookSearch.matches[it].range }
        val localCur = currentMatchIndex?.let { g -> indices.indexOf(g).takeIf { it >= 0 } }
        editor.setSearchMatches(ranges, localCur)
    }

    // ---- Spelling ----

    private fun scheduleSpellingCheck(delayMs: Long = 500L) {
        spellingDebounceJob?.cancel()
        if (!checkSpelling) return
        spellingDebounceJob = viewModelScope.launch {
            delay(delayMs)
            val book = currentBook ?: return@launch
            if (loadedSceneId == null || !editor.isReady) return@launch
            val text = editor.getText() ?: return@launch
            val wikiNames = wikiEntries.flatMap { it.names }
            val result = spellChecker.check(
                text = text,
                language = book.manifest.language,
                wikiNames = wikiNames,
                bookWords = book.manifest.words.orEmpty(),
                ignoredWords = ignoredWordsSession
            )
            lastSpellingResult = result
            editor.setMisspellings(result.misspellings, result.hints)
        }
    }

    fun replaceMarkedWord(help: SpellingHelp, replacement: String) {
        viewModelScope.launch {
            val text = editor.getText() ?: return@launch
            if (help.range.to <= text.length && text.substring(help.range.from, help.range.to) == help.word) {
                editor.replaceRange(help.range.from, help.range.to, replacement)
                if (loadedSceneId != null) sceneDirty = true
                scheduleSpellingCheck(150L)
            }
        }
    }

    fun allowWordInBook(word: String) {
        val book = currentBook ?: return
        viewModelScope.launch {
            withContext(Dispatchers.IO) {
                book.updateManifest { it.allowWord(word).first }
            }
            reloadBookUi()
            spellingReview.drop(word) { false }
            spellingIssues = spellingReview.issues
            scheduleSpellingCheck(100L)
            showStatus("„$word“ für dieses Buch erlaubt")
        }
    }

    fun ignoreWordForSession(word: String) {
        ignoredWordsSession.add(word)
        spellingReview.drop(word) { false }
        spellingIssues = spellingReview.issues
        scheduleSpellingCheck(100L)
    }

    fun openWholeBookSpelling() {
        val book = currentBook ?: return
        activeSheet = ActiveSheet.SPELLING
        viewModelScope.launch {
            spellingCheckingBook = true
            try {
                flushOpenSceneToDisk()
                val wikiNames = wikiEntries.flatMap { it.names }
                val bookWords = book.manifest.words.orEmpty()
                val lang = book.manifest.language
                val scenes = book.manifest.textIds.map { id ->
                    val body = withContext(Dispatchers.IO) { book.readScene(id).body }
                    val res = spellChecker.check(body, lang, wikiNames, bookWords, ignoredWordsSession)
                    Triple(id, body, res.toFinds())
                }
                spellingReview.setAll(scenes)
                spellingIssues = spellingReview.issues
            } finally {
                spellingCheckingBook = false
            }
        }
    }

    fun replaceSpellingEverywhere(issue: SpellingIssue, replacement: String) {
        val book = currentBook ?: return
        viewModelScope.launch {
            flushOpenSceneToDisk()
            book.versions.snapshot(prefs.deviceId, authorName.ifBlank { "Zadur" })
            val byScene = issue.occurrences.groupBy { it.sceneId }
            for ((sid, occs) in byScene) {
                val ranges = occs.map { it.range }
                if (sid == loadedSceneId) {
                    editor.replaceRanges(ranges, replacement)
                    sceneDirty = true
                    flushOpenSceneToDisk()
                } else {
                    withContext(Dispatchers.IO) {
                        val body = book.readScene(sid).body
                        book.writeSceneBody(sid, SpellingReview.replacing(ranges, body, replacement))
                    }
                }
            }
            showStatus(SpellingIssue.replaced(issue.word, replacement, issue.occurrences.size))
            openWholeBookSpelling()
        }
    }

    // ---- Signing, Timestamps & Proofs ----

    fun refreshProofSummary() {
        val book = currentBook ?: return
        viewModelScope.launch {
            val stamps = book.stamps().all()
            allStamps = stamps
            val latest = stamps.values.flatten().maxOfOrNull { it.time }
            proofSummaryText = ProofSummary.text(
                signs = signingEnabled,
                timestampsOn = timestampsEnabled,
                isStamping = isStamping,
                pending = book.stamps().pending.size,
                last = latest
            )
        }
    }

    fun openProofs() {
        refreshProofSummary()
        activeSheet = ActiveSheet.PROOFS
    }

    fun stampCurrentVersionNow() {
        val book = currentBook ?: return
        viewModelScope.launch {
            isStamping = true
            refreshProofSummary()
            try {
                book.stamps().queueVersion("HEAD")
                processStampsInternal()
            } catch (e: Exception) {
                showStatus("Zeitstempel fehlgeschlagen: ${e.message}", 5000)
            } finally {
                isStamping = false
                refreshProofSummary()
            }
        }
    }

    private suspend fun processStampsInternal() {
        val book = currentBook ?: return
        isStamping = true
        refreshProofSummary()
        try {
            val run = book.stamps().process(prefs.timestampAuthorities, TimestampClient())
            if (run.stamped > 0) {
                log("${run.stamped} Zeitstempel erhalten")
                showStatus("${run.stamped} Zeitstempel erhalten")
            } else if (run.problems.isNotEmpty()) {
                log("Zeitstempel-Problem: ${run.problems.first()}")
                showStatus(run.problems.first(), 5000)
            }
        } finally {
            isStamping = false
            refreshProofSummary()
        }
    }

    suspend fun testTimestampAuthorities(): List<Pair<TimestampAuthority, String>> {
        val client = TimestampClient()
        val digest = "Zadur-Test".toByteArray().let { java.security.MessageDigest.getInstance("SHA-256").digest(it) }
        return prefs.timestampAuthorities.map { auth ->
            try {
                val res = client.stamp(digest, auth)
                auth to "OK (${ProofSummary.relative(res.time)})"
            } catch (e: Exception) {
                auth to "Fehler: ${e.message}"
            }
        }
    }

    suspend fun checkExportedFile(file: File): String {
        val book = currentBook ?: return "Kein Buch geöffnet."
        return try {
            book.stamps().checkFile(file).first
        } catch (e: Exception) {
            "Prüfung fehlgeschlagen: ${e.message}"
        }
    }

    suspend fun buildVersionProofZip(commitHash: String): File? {
        val book = currentBook ?: return null
        val folderName = "Nachweis-${book.manifest.title.replace(Regex("[^\\p{L}\\p{N}\\- ]"), "").trim()}-${commitHash.take(7)}"
        val workDir = File(proofsCacheDir, folderName).apply { deleteRecursively(); mkdirs() }
        val stamps = book.stamps().all()[commitHash].orEmpty()
        val knownKeys = book.signers.all().map { it.key }
        val sig = book.engine.signatures(listOf(commitHash), knownKeys)[commitHash]
        val proofSigner = currentSigner()?.let { signer ->
            Proof.Signer(signer.publicKey.comment) { file ->
                val data = signer.sign(file.readBytes(), DetachedSignature.NAMESPACE).toByteArray(Charsets.UTF_8)
                DetachedSignature.ssh(data, file.name, signer.publicKey)
            }
        }
        Proof.writeVersion(
            commit = commitHash,
            book = Proof.Source(book.manifest.title, book.manifest.authors, book.stamps()),
            stamps = stamps,
            signing = proofSigner,
            versionSignature = sig,
            folder = workDir
        )
        val zipOut = File(proofsCacheDir, "$folderName.zip").apply { delete() }
        ZipCheck.packDirectory(workDir, zipOut) { false }
        workDir.deleteRecursively()
        return zipOut
    }

    // ---- Copies & Backups ----

    fun saveBookCopy(copyName: String, disconnectServer: Boolean) {
        val book = currentBook ?: return
        viewModelScope.launch {
            busy = true
            try {
                flushOpenSceneToDisk()
                val newDir = BookCopy.copy(book.bookDir, booksDir, copyName, disconnectServer)
                activeSheet = ActiveSheet.NONE
                refreshLibrary()
                openBook(newDir)
                showStatus("Kopie „$copyName“ erstellt und geöffnet")
            } catch (e: Exception) {
                showStatus("Kopie fehlgeschlagen: ${e.message}", 5000)
            } finally {
                busy = false
            }
        }
    }

    fun openBackups() {
        refreshBackupsList()
        activeSheet = ActiveSheet.BACKUPS
    }

    private fun refreshBackupsList() {
        val book = currentBook ?: return
        backupsList = Backup.list(defaultBackupsDir, book.manifest.title, book.bookDir)
    }

    fun createBackupNow(alsoCopyToSaf: Boolean = true) {
        val book = currentBook ?: return
        viewModelScope.launch {
            busy = true
            try {
                flushOpenSceneToDisk()
                val target = withContext(Dispatchers.IO) {
                    val tempZip = Backup.pack(book.bookDir, getApplication<Application>().cacheDir)
                    val dest = Backup.freeFile(defaultBackupsDir, book.manifest.title, book.bookDir)
                    tempZip.copyTo(dest, overwrite = true)
                    tempZip.parentFile?.deleteRecursively()
                    Backup.rotate(defaultBackupsDir, book.manifest.title, book.bookDir, backupKeepCount)
                    if (alsoCopyToSaf) copyFileToBackupTreeIfSet(dest)
                    dest
                }
                prefs.lastAutoBackupMillis = System.currentTimeMillis()
                refreshBackupsList()
                log("Backup erstellt: ${target.name}")
                showStatus("Backup erstellt")
            } catch (e: Exception) {
                showStatus("Backup fehlgeschlagen: ${e.message}", 5000)
            } finally {
                busy = false
            }
        }
    }

    private fun copyFileToBackupTreeIfSet(sourceZip: File) {
        val uriStr = backupTreeUri ?: return
        try {
            val ctx = getApplication<Application>()
            val tree = DocumentFile.fromTreeUri(ctx, Uri.parse(uriStr)) ?: return
            val doc = tree.createFile("application/zip", sourceZip.name) ?: return
            ctx.contentResolver.openOutputStream(doc.uri)?.use { out ->
                sourceZip.inputStream().use { it.copyTo(out) }
            }
        } catch (_: Exception) {
        }
    }

    private suspend fun maybeAutoBackup() {
        if (!autoBackupEnabled) return
        val now = System.currentTimeMillis()
        if (now - prefs.lastAutoBackupMillis < Backup.AUTOMATIC_INTERVAL_MILLIS) return
        val book = currentBook ?: return
        try {
            withContext(Dispatchers.IO) {
                val tempZip = Backup.pack(book.bookDir, getApplication<Application>().cacheDir)
                val dest = Backup.freeFile(defaultBackupsDir, book.manifest.title, book.bookDir)
                tempZip.copyTo(dest, overwrite = true)
                tempZip.parentFile?.deleteRecursively()
                Backup.rotate(defaultBackupsDir, book.manifest.title, book.bookDir, backupKeepCount)
                copyFileToBackupTreeIfSet(dest)
            }
            prefs.lastAutoBackupMillis = now
            log("Automatisches Backup erstellt")
        } catch (_: Exception) {
        }
    }

    fun restoreBackupFromFile(zipFile: File) {
        viewModelScope.launch {
            busy = true
            try {
                val restored = withContext(Dispatchers.IO) {
                    Backup.unpack(zipFile, booksDir, getApplication<Application>().cacheDir)
                }
                activeSheet = ActiveSheet.NONE
                refreshLibrary()
                openBook(restored)
                showStatus("Backup wiederhergestellt")
            } catch (e: Exception) {
                showStatus("Wiederherstellen fehlgeschlagen: ${e.message}", 5000)
            } finally {
                busy = false
            }
        }
    }

    // ---- Export ----

    fun openExport() {
        lastExportResult = null
        activeSheet = ActiveSheet.EXPORT
    }

    fun exportBook(options: ExportOptions) {
        val book = currentBook ?: return
        viewModelScope.launch {
            busy = true
            try {
                flushOpenSceneToDisk()
                book.saveVersion(activeMinutes = activeMinutesCount.takeIf { it > 0 })
                activeMinutesCount = 0
                val head = book.engine.resolve("HEAD") ?: "0000000"
                val stamp = ExportStamp(head, Instant.now(), branchName, book.totalWords())
                val safeTitle = book.manifest.title.replace(Regex("[/\\\\:*?\"<>|]"), "-").trim().ifEmpty { "Buch" }
                val fileName = "$safeTitle.${options.format.fileExtension}"
                exportsCacheDir.listFiles()?.forEach { it.delete() }
                val targetFile = File(exportsCacheDir, fileName)

                withContext(Dispatchers.IO) {
                    val coverFile = book.manifest.cover?.let { File(book.bookDir, it) }?.takeIf { it.isFile }
                    val coverForEpub = if (options.format == ExportFormat.EPUB) ImageSanitizer.readCoverForEpub(coverFile) else null
                    val content = BookContent(book.manifest, book.bookDir) { book.readScene(it) }
                    BookExport.write(content, options, stamp, targetFile, coverForEpub, pdfRenderer)
                }

                book.versions.markExport(options.format, fileName, authorName.ifBlank { "Zadur" })
                if (timestampsEnabled) {
                    book.stamps().queueFile(targetFile, head)
                    launch { processStampsInternal() }
                }
                lastExportResult = ExportResult(targetFile, options.format, stamp)
                log("Exportiert: $fileName")
                showStatus("„$fileName“ erstellt")
            } catch (e: Exception) {
                showStatus("Export fehlgeschlagen: ${e.message}", 5000)
            } finally {
                busy = false
            }
        }
    }

    // ---- Helpers ----

    fun formatEditor(format: EditorFormat) {
        viewModelScope.launch { editor.format(format) }
    }

    fun insertTodoInEditor() {
        viewModelScope.launch { editor.insertTodo() }
    }

    fun insertCommentInEditor(text: String) {
        viewModelScope.launch { editor.insertComment(text) }
    }

    fun sceneTitleById(id: String): String {
        contents.chapters.forEach { ch -> ch.scenes.firstOrNull { it.id == id }?.let { return it.title } }
        contents.front.firstOrNull { it.id == id }?.let { return it.scene.title }
        contents.back.firstOrNull { it.id == id }?.let { return it.scene.title }
        contents.unplaced.firstOrNull { it.id == id }?.let { return it.title }
        return id
    }

    private fun nowTime(): String =
        LocalTime.now().format(DateTimeFormatter.ofPattern("HH:mm", Locale.GERMAN))

    override fun onCleared() {
        snapshotTimerJob?.cancel()
        currentBook?.close()
        editor.destroy()
        super.onCleared()
    }
}
