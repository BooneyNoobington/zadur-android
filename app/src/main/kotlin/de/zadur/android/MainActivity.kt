package de.zadur.android

import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.provider.OpenableColumns
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.viewModels
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.core.content.FileProvider
import androidx.lifecycle.lifecycleScope
import de.zadur.android.ui.ActiveSheet
import de.zadur.android.ui.ZadurViewModel
import de.zadur.android.ui.library.LibraryScreen
import de.zadur.android.ui.library.LoginDialog
import de.zadur.android.ui.library.ServerSheetDialog
import de.zadur.android.ui.library.UntrustedCertDialog
import de.zadur.android.ui.sheets.BackupsSheet
import de.zadur.android.ui.sheets.BookDetailsSheet
import de.zadur.android.ui.sheets.CommentsSheet
import de.zadur.android.ui.sheets.DetailsSheet
import de.zadur.android.ui.sheets.ExperimentsSheet
import de.zadur.android.ui.sheets.ExportSheet
import de.zadur.android.ui.sheets.FeedbackSheet
import de.zadur.android.ui.sheets.MergeResolutionScreen
import de.zadur.android.ui.sheets.MilestoneDialog
import de.zadur.android.ui.sheets.ProofsSheet
import de.zadur.android.ui.sheets.SaveCopyDialog
import de.zadur.android.ui.sheets.SpellingReviewSheet
import de.zadur.android.ui.sheets.StatsSheet
import de.zadur.android.ui.sheets.TimelineSheet
import de.zadur.android.ui.sheets.VerlaufSheet
import de.zadur.android.ui.sheets.WikiSheet
import de.zadur.android.ui.theme.ZadurTheme
import de.zadur.android.ui.workspace.BookWorkspaceScreen
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File

class MainActivity : ComponentActivity() {
    private val vm: ZadurViewModel by viewModels()

    private var pendingCoverBookDir: File? = null
    private var pendingFeedbackRefersTo: String? = null
    private var lastFileVerifyResult by mutableStateOf<String?>(null)

    private val coverPicker = registerForActivityResult(ActivityResultContracts.GetContent()) { uri ->
        val dir = pendingCoverBookDir ?: return@registerForActivityResult
        if (uri != null) {
            copyUriToCache(uri, "cover_pick") { file -> vm.setBookCover(dir, file) }
        }
    }

    private val backupRestorePicker = registerForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) {
            copyUriToCache(uri, "restore_backup.crea.zip") { file -> vm.restoreBackupFromFile(file) }
        }
    }

    private val backupFolderPicker = registerForActivityResult(ActivityResultContracts.OpenDocumentTree()) { uri ->
        if (uri != null) {
            try {
                contentResolver.takePersistableUriPermission(
                    uri,
                    Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION
                )
                vm.setBackupFolderUri(uri.toString())
                vm.showStatus("Backup-Ordner gespeichert")
            } catch (e: Exception) {
                vm.showStatus("Ordner-Berechtigung fehlgeschlagen: ${e.message}")
            }
        }
    }

    private val feedbackWordPicker = registerForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) {
            copyUriToCache(uri, "feedback.docx") { file -> vm.importDocxFeedback(file, pendingFeedbackRefersTo) }
        }
    }

    private val verifyFilePicker = registerForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) {
            copyUriToCache(uri, "verify_file") { file ->
                lifecycleScope.launch {
                    lastFileVerifyResult = vm.checkExportedFile(file)
                }
            }
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()

        setContent {
            ZadurTheme(mode = vm.themeMode) { isDark ->
                LaunchedEffect(isDark) {
                    enableEdgeToEdge(
                        statusBarStyle = if (isDark) SystemBarStyle.dark(android.graphics.Color.TRANSPARENT)
                        else SystemBarStyle.light(android.graphics.Color.TRANSPARENT, android.graphics.Color.TRANSPARENT)
                    )
                }

                val mergeState = vm.openMerge
                when {
                    mergeState != null -> {
                        MergeResolutionScreen(
                            state = mergeState,
                            vm = vm,
                            isDark = isDark,
                            onCancel = { vm.openMerge = null }
                        )
                    }
                    vm.bookTitle == null -> {
                        LibraryScreen(
                            vm = vm,
                            onPickCoverForBook = { dir ->
                                pendingCoverBookDir = dir
                                coverPicker.launch("image/*")
                            },
                            onPickBackupToRestore = { backupRestorePicker.launch(arrayOf("*/*")) },
                            onPickBackupFolder = { backupFolderPicker.launch(null) }
                        )
                    }
                    else -> {
                        BookWorkspaceScreen(vm = vm, isDark = isDark)

                        // Active modal sheets & dialogs inside an open book
                        when (vm.activeSheet) {
                            ActiveSheet.VERLAUF -> VerlaufSheet(
                                vm = vm,
                                isDark = isDark,
                                onDismiss = { vm.activeSheet = ActiveSheet.NONE },
                                onShareProofFile = { zip -> shareFile(zip, "application/zip") }
                            )
                            ActiveSheet.WIKI -> WikiSheet(vm = vm, onDismiss = { vm.activeSheet = ActiveSheet.NONE })
                            ActiveSheet.COMMENTS -> CommentsSheet(vm = vm, onDismiss = { vm.activeSheet = ActiveSheet.NONE })
                            ActiveSheet.FEEDBACK -> FeedbackSheet(
                                vm = vm,
                                onDismiss = { vm.activeSheet = ActiveSheet.NONE },
                                onPickWordDocForFeedback = { refersTo ->
                                    pendingFeedbackRefersTo = refersTo
                                    feedbackWordPicker.launch(arrayOf("application/vnd.openxmlformats-officedocument.wordprocessingml.document", "*/*"))
                                }
                            )
                            ActiveSheet.DETAILS -> DetailsSheet(vm = vm, onDismiss = { vm.activeSheet = ActiveSheet.NONE })
                            ActiveSheet.BOOK_DETAILS -> BookDetailsSheet(vm = vm, onDismiss = { vm.activeSheet = ActiveSheet.NONE })
                            ActiveSheet.STATS -> StatsSheet(vm = vm, onDismiss = { vm.activeSheet = ActiveSheet.NONE })
                            ActiveSheet.TIMELINE -> TimelineSheet(vm = vm, onDismiss = { vm.activeSheet = ActiveSheet.NONE })
                            ActiveSheet.PROOFS -> ProofsSheet(
                                vm = vm,
                                onDismiss = { vm.activeSheet = ActiveSheet.NONE },
                                onPickFileToVerify = { verifyFilePicker.launch(arrayOf("*/*")) },
                                onShareProofZip = { zip -> shareFile(zip, "application/zip") },
                                lastFileCheckResult = lastFileVerifyResult
                            )
                            ActiveSheet.SPELLING -> SpellingReviewSheet(vm = vm, onDismiss = { vm.activeSheet = ActiveSheet.NONE })
                            ActiveSheet.EXPERIMENTS -> ExperimentsSheet(vm = vm, onDismiss = { vm.activeSheet = ActiveSheet.NONE })
                            ActiveSheet.MILESTONE -> MilestoneDialog(vm = vm, onDismiss = { vm.activeSheet = ActiveSheet.NONE })
                            ActiveSheet.SAVE_COPY -> SaveCopyDialog(vm = vm, onDismiss = { vm.activeSheet = ActiveSheet.NONE })
                            ActiveSheet.BACKUPS -> BackupsSheet(
                                vm = vm,
                                onDismiss = { vm.activeSheet = ActiveSheet.NONE },
                                onShareFile = ::shareFile,
                                onPickBackupFolder = { backupFolderPicker.launch(null) },
                                onPickBackupToRestore = { backupRestorePicker.launch(arrayOf("*/*")) }
                            )
                            ActiveSheet.EXPORT -> ExportSheet(
                                vm = vm,
                                onDismiss = { vm.activeSheet = ActiveSheet.NONE },
                                onOpenFile = ::openFile,
                                onShareFile = ::shareFile
                            )
                            else -> Unit
                        }

                        vm.serverTask?.let { task ->
                            ServerSheetDialog(vm = vm, task = task, onDismiss = { vm.serverTask = null })
                        }
                    }
                }

                // Shared overlays
                LoginDialog(vm = vm)
                UntrustedCertDialog(vm = vm)
            }
        }
    }

    override fun onPause() {
        super.onPause()
        vm.onAppBackgrounded()
    }

    override fun onResume() {
        super.onResume()
        vm.onAppResumed()
    }

    private fun copyUriToCache(uri: Uri, fallbackName: String, onReady: (File) -> Unit) {
        lifecycleScope.launch {
            val file = withContext(Dispatchers.IO) {
                val displayName = queryDisplayName(uri) ?: fallbackName
                val safeName = displayName.replace(Regex("[/\\\\:*?\"<>|]"), "_")
                val out = File(cacheDir, "pick_${System.currentTimeMillis()}_$safeName")
                contentResolver.openInputStream(uri)?.use { input ->
                    out.outputStream().use { output -> input.copyTo(output) }
                } ?: return@withContext null
                out
            }
            if (file != null) onReady(file)
        }
    }

    private fun queryDisplayName(uri: Uri): String? = try {
        contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { c ->
            if (c.moveToFirst()) c.getString(0) else null
        }
    } catch (_: Exception) {
        null
    }

    private fun shareFile(file: File, mimeType: String) {
        try {
            val uri = FileProvider.getUriForFile(this, "${packageName}.fileprovider", file)
            val intent = Intent(Intent.ACTION_SEND).apply {
                type = mimeType
                putExtra(Intent.EXTRA_STREAM, uri)
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            }
            startActivity(Intent.createChooser(intent, file.name))
        } catch (e: Exception) {
            vm.showStatus("Teilen fehlgeschlagen: ${e.message}")
        }
    }

    private fun openFile(file: File, mimeType: String) {
        try {
            val uri = FileProvider.getUriForFile(this, "${packageName}.fileprovider", file)
            val intent = Intent(Intent.ACTION_VIEW).apply {
                setDataAndType(uri, mimeType)
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            }
            startActivity(intent)
        } catch (_: Exception) {
            shareFile(file, mimeType)
        }
    }
}
