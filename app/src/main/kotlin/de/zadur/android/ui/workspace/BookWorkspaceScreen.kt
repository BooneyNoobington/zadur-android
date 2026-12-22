package de.zadur.android.ui.workspace

import android.view.ViewGroup
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.Comment
import androidx.compose.material.icons.automirrored.filled.MenuBook
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Archive
import androidx.compose.material.icons.filled.ArrowDropDown
import androidx.compose.material.icons.filled.BarChart
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.CloudUpload
import androidx.compose.material.icons.filled.ContentCopy
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Description
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.FormatBold
import androidx.compose.material.icons.filled.FormatItalic
import androidx.compose.material.icons.filled.FormatQuote
import androidx.compose.material.icons.filled.History
import androidx.compose.material.icons.filled.Inbox
import androidx.compose.material.icons.filled.Info
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material.icons.filled.KeyboardArrowUp
import androidx.compose.material.icons.filled.KeyboardHide
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.filled.Science
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.Share
import androidx.compose.material.icons.filled.Spellcheck
import androidx.compose.material.icons.filled.Sync
import androidx.compose.material.icons.filled.Timeline
import androidx.compose.material.icons.filled.Verified
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.AssistChip
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledTonalIconButton
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.material3.VerticalDivider
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import de.zadur.android.editor.EditorFormat
import de.zadur.android.editor.SpellingHelp
import de.zadur.android.ui.ActiveSheet
import de.zadur.android.ui.ChapterRow
import de.zadur.android.ui.PageRow
import de.zadur.android.ui.SceneRow
import de.zadur.android.ui.ServerTask
import de.zadur.android.ui.ZadurViewModel
import de.zadur.android.ui.theme.ZadurColors
import de.zadur.core.model.BookSearch
import de.zadur.core.model.PageKind
import de.zadur.core.model.SceneStatus
import de.zadur.core.model.TextExcerpt
import de.zadur.core.model.WikiKind
import java.io.File
import java.text.NumberFormat
import java.util.Locale

@Composable
fun BookWorkspaceScreen(
    vm: ZadurViewModel,
    isDark: Boolean
) {
    BoxWithConstraints(modifier = Modifier.fillMaxSize()) {
        val isWide = maxWidth >= 840.dp

        LaunchedEffect(isWide, vm.openBookDir) {
            if (isWide && vm.selectedSceneId == null) {
                val first = vm.manifest?.sceneIds?.firstOrNull() ?: vm.manifest?.textIds?.firstOrNull()
                if (first != null) vm.selectScene(first)
            }
        }

        if (isWide) {
            Row(modifier = Modifier.fillMaxSize()) {
                Box(modifier = Modifier.width(320.dp).fillMaxHeight()) {
                    TableOfContentsPane(vm = vm, isCompact = false)
                }
                VerticalDivider()
                Box(modifier = Modifier.weight(1f).fillMaxHeight()) {
                    SceneEditorPane(vm = vm, isCompact = false, isDark = isDark)
                }
            }
        } else {
            if (vm.selectedSceneId != null) {
                BackHandler {
                    vm.editor.hideKeyboard()
                    vm.selectScene(null)
                }
                SceneEditorPane(vm = vm, isCompact = true, isDark = isDark)
            } else {
                BackHandler { vm.closeBook() }
                TableOfContentsPane(vm = vm, isCompact = true)
            }
        }

        // Floating status pill at bottom center
        if (vm.statusMessage.isNotEmpty() && vm.serverTask == null && vm.loginRequest == null) {
            Surface(
                shape = RoundedCornerShape(24.dp),
                tonalElevation = 6.dp,
                shadowElevation = 4.dp,
                color = MaterialTheme.colorScheme.inverseSurface,
                modifier = Modifier
                    .align(Alignment.BottomCenter)
                    .padding(bottom = 76.dp, start = 16.dp, end = 16.dp)
            ) {
                Text(
                    vm.statusMessage,
                    color = MaterialTheme.colorScheme.inverseOnSurface,
                    style = MaterialTheme.typography.bodySmall,
                    modifier = Modifier.padding(horizontal = 16.dp, vertical = 9.dp)
                )
            }
        }
    }

    // Confirm unknown server before pushing
    vm.unknownServerToConfirm?.let { addr ->
        AlertDialog(
            onDismissRequest = { vm.unknownServerToConfirm = null },
            title = { Text("Mit diesem Server abgleichen?") },
            text = {
                Text("Dieses Buch nennt einen Server, den dieses Gerät noch nicht kennt:\n\n$addr\n\nDas ganze Buch geht dorthin. Stimm nur zu, wenn es dein Server ist.")
            },
            confirmButton = {
                Button(onClick = { vm.trustPendingServerAndSync() }) { Text("Abgleichen") }
            },
            dismissButton = {
                TextButton(onClick = { vm.unknownServerToConfirm = null }) { Text("Abbrechen") }
            }
        )
    }
}

@OptIn(ExperimentalMaterial3Api::class, ExperimentalFoundationApi::class)
@Composable
private fun TableOfContentsPane(vm: ZadurViewModel, isCompact: Boolean) {
    var titleMenuOpen by remember { mutableStateOf(false) }
    var addMenuOpen by remember { mutableStateOf(false) }
    var renamingScene by remember { mutableStateOf<Pair<String, String>?>(null) }
    var renamingChapter by remember { mutableStateOf<Pair<String, String>?>(null) }
    var deletingScene by remember { mutableStateOf<SceneRow?>(null) }
    val nf = remember { NumberFormat.getIntegerInstance(Locale.GERMAN) }

    Scaffold(
        topBar = {
            TopAppBar(
                navigationIcon = {
                    IconButton(onClick = { vm.closeBook() }) {
                        Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Bücher")
                    }
                },
                title = {
                    Box {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            modifier = Modifier
                                .clip(RoundedCornerShape(6.dp))
                                .clickable { titleMenuOpen = true }
                                .padding(horizontal = 4.dp, vertical = 2.dp)
                        ) {
                            Text(
                                vm.bookTitle.orEmpty(),
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                                fontWeight = FontWeight.SemiBold,
                                modifier = Modifier.weight(1f, fill = false)
                            )
                            Icon(Icons.Default.ArrowDropDown, contentDescription = "Buchmenü")
                        }
                        BookTitleMenu(vm = vm, expanded = titleMenuOpen, onDismiss = { titleMenuOpen = false })
                    }
                },
                actions = {
                    if (isCompact) {
                        IconButton(enabled = !vm.busy, onClick = { vm.saveVersion() }) {
                            Icon(Icons.Default.CheckCircle, contentDescription = "Version sichern")
                        }
                        IconButton(enabled = !vm.busy, onClick = { vm.sync() }) {
                            Icon(
                                if (vm.hasServer) Icons.Default.Sync else Icons.Default.CloudUpload,
                                contentDescription = if (vm.hasServer) "Abgleichen" else "Mit Server verbinden"
                            )
                        }
                        IconButton(enabled = !vm.busy, onClick = { vm.openVerlauf() }) {
                            Icon(Icons.Default.History, contentDescription = "Verlauf")
                        }
                    }
                },
                colors = TopAppBarDefaults.topAppBarColors(containerColor = MaterialTheme.colorScheme.surface)
            )
        },
        bottomBar = {
            Surface(tonalElevation = 2.dp) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .navigationBarsPadding()
                        .padding(horizontal = 14.dp, vertical = 8.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                        if (vm.isOnExperiment) {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(4.dp),
                                modifier = Modifier.clickable { vm.openExperiments() }
                            ) {
                                Icon(Icons.Default.Science, null, modifier = Modifier.size(14.dp), tint = MaterialTheme.colorScheme.primary)
                                Text(
                                    vm.branchName,
                                    style = MaterialTheme.typography.labelMedium,
                                    color = MaterialTheme.colorScheme.primary,
                                    fontWeight = FontWeight.SemiBold,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                            }
                        }
                        vm.serverTaskNote?.let { task ->
                            Text(
                                task.text,
                                style = MaterialTheme.typography.labelMedium,
                                color = if (task.isConflict) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.primary,
                                fontWeight = FontWeight.SemiBold,
                                modifier = Modifier.clickable { vm.sync() }
                            )
                        }
                        val wordLabel = if (vm.totalWords == 1) "1 Wort" else "${nf.format(vm.totalWords)} Wörter"
                        val suffix = if (vm.hasServer) vm.serverNote else "nur auf diesem Gerät"
                        Text(
                            listOfNotNull(wordLabel, suffix).joinToString(" · "),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.clickable { vm.openStats() }
                        )
                    }
                    Box {
                        FilledTonalIconButton(enabled = !vm.busy, onClick = { addMenuOpen = true }) {
                            Icon(Icons.Default.Add, contentDescription = "Neu")
                        }
                        DropdownMenu(expanded = addMenuOpen, onDismissRequest = { addMenuOpen = false }) {
                            DropdownMenuItem(
                                text = { Text("Neue Szene") },
                                onClick = { addMenuOpen = false; vm.addScene() }
                            )
                            DropdownMenuItem(
                                text = { Text("Neues Kapitel") },
                                onClick = { addMenuOpen = false; vm.addChapter() }
                            )
                            HorizontalDivider()
                            PageKind.entries.forEach { kind ->
                                DropdownMenuItem(
                                    text = { Text("Buchseite: ${kind.label}") },
                                    onClick = { addMenuOpen = false; vm.addBookPage(kind) }
                                )
                            }
                        }
                    }
                }
            }
        }
    ) { padding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(padding)
                .background(MaterialTheme.colorScheme.background)
        ) {
            // Whole-book search bar
            OutlinedTextField(
                value = vm.searchQuery,
                onValueChange = {
                    vm.searchActive = it.isNotEmpty()
                    vm.updateSearch(it)
                },
                placeholder = { Text("Im ganzen Buch suchen") },
                leadingIcon = { Icon(Icons.Default.Search, null, modifier = Modifier.size(18.dp)) },
                trailingIcon = {
                    if (vm.searchQuery.isNotEmpty()) {
                        IconButton(onClick = { vm.closeSearch() }) {
                            Icon(Icons.Default.Close, contentDescription = "Suche schließen", modifier = Modifier.size(18.dp))
                        }
                    }
                },
                singleLine = true,
                shape = RoundedCornerShape(12.dp),
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 12.dp, vertical = 6.dp)
            )

            if (vm.searchActive && vm.searchQuery.isNotEmpty()) {
                SearchResultsList(vm = vm)
            } else {
                LazyColumn(
                    modifier = Modifier.fillMaxSize(),
                    contentPadding = PaddingValues(bottom = 24.dp)
                ) {
                    if (vm.contents.front.isNotEmpty()) {
                        item { SectionHeader("BUCHANFANG") }
                        items(vm.contents.front, key = { "f-${it.id}" }) { page ->
                            PageRowItem(
                                page = page,
                                selected = vm.selectedSceneId == page.id,
                                onSelect = { vm.selectScene(page.id) },
                                onRename = { renamingScene = page.id to page.scene.title },
                                onDetails = { vm.openDetails(sceneId = page.id) },
                                onMoveUp = { vm.movePage(page.id, -1) },
                                onMoveDown = { vm.movePage(page.id, 1) },
                                onDelete = { deletingScene = page.scene }
                            )
                        }
                    }

                    vm.contents.chapters.forEachIndexed { chIdx, chapter ->
                        if (chapter.partTitle != null) {
                            item(key = "part-${chapter.id}") {
                                Text(
                                    chapter.partTitle.uppercase(),
                                    style = MaterialTheme.typography.labelSmall,
                                    fontWeight = FontWeight.Bold,
                                    color = MaterialTheme.colorScheme.primary,
                                    modifier = Modifier.padding(start = 16.dp, end = 16.dp, top = 14.dp, bottom = 2.dp)
                                )
                            }
                        }
                        item(key = "ch-${chapter.id}") {
                            ChapterHeaderItem(
                                chapter = chapter,
                                canMoveUp = chIdx > 0,
                                canMoveDown = chIdx < vm.contents.chapters.lastIndex,
                                canDissolve = vm.contents.chapters.size > 1,
                                onRename = { renamingChapter = chapter.id to chapter.title },
                                onDetails = { vm.openDetails(sceneId = null, chapterId = chapter.id) },
                                onNewScene = { vm.addScene(chapterId = chapter.id, afterSceneId = chapter.scenes.lastOrNull()?.id) },
                                onNewChapterAfter = { vm.addChapter(afterChapterId = chapter.id) },
                                onMoveUp = { vm.shiftChapterOrder(chapter.id, -1) },
                                onMoveDown = { vm.shiftChapterOrder(chapter.id, 1) },
                                onDissolve = { vm.dissolveChapter(chapter.id) }
                            )
                        }
                        items(chapter.scenes, key = { "s-${it.id}" }) { scene ->
                            val sIdx = chapter.scenes.indexOfFirst { it.id == scene.id }
                            SceneRowItem(
                                scene = scene,
                                selected = vm.selectedSceneId == scene.id,
                                chapters = vm.contents.chapters,
                                currentChapterId = chapter.id,
                                canMoveUp = sIdx > 0,
                                canMoveDown = sIdx < chapter.scenes.lastIndex,
                                onSelect = { vm.selectScene(scene.id) },
                                onDetails = { vm.openDetails(sceneId = scene.id) },
                                onRename = { renamingScene = scene.id to scene.title },
                                onNewAfter = { vm.addScene(chapterId = chapter.id, afterSceneId = scene.id) },
                                onMoveUp = { vm.shiftSceneOrder(scene.id, chapter.id, -1) },
                                onMoveDown = { vm.shiftSceneOrder(scene.id, chapter.id, 1) },
                                onMoveToChapter = { targetId -> vm.moveSceneToChapter(scene.id, targetId) },
                                onMakePage = { kind -> vm.convertSceneToPage(scene.id, kind) },
                                onDelete = { deletingScene = scene }
                            )
                        }
                    }

                    if (vm.contents.back.isNotEmpty()) {
                        item { SectionHeader("BUCHENDE") }
                        items(vm.contents.back, key = { "b-${it.id}" }) { page ->
                            PageRowItem(
                                page = page,
                                selected = vm.selectedSceneId == page.id,
                                onSelect = { vm.selectScene(page.id) },
                                onRename = { renamingScene = page.id to page.scene.title },
                                onDetails = { vm.openDetails(sceneId = page.id) },
                                onMoveUp = { vm.movePage(page.id, -1) },
                                onMoveDown = { vm.movePage(page.id, 1) },
                                onDelete = { deletingScene = page.scene }
                            )
                        }
                    }

                    if (vm.contents.unplaced.isNotEmpty()) {
                        item { SectionHeader("NICHT ZUGEORDNET") }
                        items(vm.contents.unplaced, key = { "u-${it.id}" }) { scene ->
                            SceneRowItem(
                                scene = scene,
                                selected = vm.selectedSceneId == scene.id,
                                chapters = vm.contents.chapters,
                                currentChapterId = null,
                                canMoveUp = false,
                                canMoveDown = false,
                                onSelect = { vm.selectScene(scene.id) },
                                onDetails = { vm.openDetails(sceneId = scene.id) },
                                onRename = { renamingScene = scene.id to scene.title },
                                onNewAfter = null,
                                onMoveUp = {},
                                onMoveDown = {},
                                onMoveToChapter = { targetId -> vm.moveSceneToChapter(scene.id, targetId) },
                                onMakePage = { kind -> vm.convertSceneToPage(scene.id, kind) },
                                onDelete = { deletingScene = scene }
                            )
                        }
                    }
                }
            }
        }
    }

    // Rename scene dialog
    renamingScene?.let { (id, current) ->
        var value by remember(id) { mutableStateOf(current) }
        AlertDialog(
            onDismissRequest = { renamingScene = null },
            title = { Text("Szene umbenennen") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedTextField(value = value, onValueChange = { value = it }, label = { Text("Titel") }, singleLine = true)
                    Text("Ohne Titel stehen die ersten Wörter der Szene im Inhaltsverzeichnis.", style = MaterialTheme.typography.bodySmall)
                }
            },
            confirmButton = {
                Button(onClick = { vm.renameScene(id, value); renamingScene = null }) { Text("Umbenennen") }
            },
            dismissButton = { TextButton(onClick = { renamingScene = null }) { Text("Abbrechen") } }
        )
    }

    // Rename chapter dialog
    renamingChapter?.let { (id, current) ->
        var value by remember(id) { mutableStateOf(current) }
        AlertDialog(
            onDismissRequest = { renamingChapter = null },
            title = { Text("Kapitel umbenennen") },
            text = { OutlinedTextField(value = value, onValueChange = { value = it }, label = { Text("Kapiteltitel") }, singleLine = true) },
            confirmButton = {
                Button(enabled = value.isNotBlank(), onClick = { vm.renameChapter(id, value); renamingChapter = null }) { Text("Umbenennen") }
            },
            dismissButton = { TextButton(onClick = { renamingChapter = null }) { Text("Abbrechen") } }
        )
    }

    // Delete scene dialog
    deletingScene?.let { target ->
        AlertDialog(
            onDismissRequest = { deletingScene = null },
            title = { Text("„${target.title}“ löschen?") },
            text = { Text("Die Szene verschwindet aus dem Buch. Bereits gesicherte Versionen bleiben im Verlauf erhalten.") },
            confirmButton = {
                Button(
                    onClick = { vm.deleteScene(target.id); deletingScene = null },
                    colors = ButtonDefaults.buttonColors(containerColor = MaterialTheme.colorScheme.error)
                ) { Text("Löschen") }
            },
            dismissButton = { TextButton(onClick = { deletingScene = null }) { Text("Abbrechen") } }
        )
    }
}

@Composable
private fun BookTitleMenu(vm: ZadurViewModel, expanded: Boolean, onDismiss: () -> Unit) {
    DropdownMenu(expanded = expanded, onDismissRequest = onDismiss) {
        DropdownMenuItem(
            text = { Text("Statistik") },
            leadingIcon = { Icon(Icons.Default.BarChart, null) },
            onClick = { onDismiss(); vm.openStats() }
        )
        DropdownMenuItem(
            text = { Text("Zeitleiste") },
            leadingIcon = { Icon(Icons.Default.Timeline, null) },
            onClick = { onDismiss(); vm.openTimeline() }
        )
        DropdownMenuItem(
            text = { Text("Nachweise & Signatur") },
            leadingIcon = { Icon(Icons.Default.Verified, null) },
            onClick = { onDismiss(); vm.openProofs() }
        )
        HorizontalDivider()
        DropdownMenuItem(
            text = { Text("Wiki") },
            leadingIcon = { Icon(Icons.AutoMirrored.Filled.MenuBook, null) },
            onClick = { onDismiss(); vm.openWiki() }
        )
        DropdownMenuItem(
            text = { Text("Kommentare & TODOs") },
            leadingIcon = { Icon(Icons.AutoMirrored.Filled.Comment, null) },
            onClick = { onDismiss(); vm.openComments() }
        )
        DropdownMenuItem(
            text = { Text(if (vm.openFeedbackCount == 0) "Feedback" else "Feedback (${vm.openFeedbackCount} offen)") },
            leadingIcon = { Icon(Icons.Default.Inbox, null) },
            onClick = { onDismiss(); vm.openFeedback() }
        )
        DropdownMenuItem(
            text = { Text("Rechtschreibung prüfen") },
            leadingIcon = { Icon(Icons.Default.Spellcheck, null) },
            onClick = { onDismiss(); vm.openWholeBookSpelling() }
        )
        HorizontalDivider()
        DropdownMenuItem(
            text = { Text("Experimente & Fassungen") },
            leadingIcon = { Icon(Icons.Default.Science, null) },
            onClick = { onDismiss(); vm.openExperiments() }
        )
        DropdownMenuItem(
            text = { Text("Meilenstein setzen …") },
            leadingIcon = { Icon(Icons.Default.History, null) },
            onClick = { onDismiss(); vm.activeSheet = ActiveSheet.MILESTONE }
        )
        HorizontalDivider()
        DropdownMenuItem(
            text = { Text("Buch-Details …") },
            leadingIcon = { Icon(Icons.Default.Info, null) },
            onClick = { onDismiss(); vm.activeSheet = ActiveSheet.BOOK_DETAILS }
        )
        DropdownMenuItem(
            text = { Text("Exportieren …") },
            leadingIcon = { Icon(Icons.Default.Share, null) },
            onClick = { onDismiss(); vm.openExport() }
        )
        DropdownMenuItem(
            text = { Text("Sichern unter …") },
            leadingIcon = { Icon(Icons.Default.ContentCopy, null) },
            onClick = { onDismiss(); vm.activeSheet = ActiveSheet.SAVE_COPY }
        )
        DropdownMenuItem(
            text = { Text("Backups …") },
            leadingIcon = { Icon(Icons.Default.Archive, null) },
            onClick = { onDismiss(); vm.openBackups() }
        )
        if (vm.hasServer) {
            DropdownMenuItem(
                text = { Text("Serveradresse ändern …") },
                leadingIcon = { Icon(Icons.Default.Sync, null) },
                onClick = { onDismiss(); vm.openServerSheet(ServerTask.CHANGE_ADDRESS) }
            )
        }
    }
}

@Composable
private fun SectionHeader(title: String) {
    Text(
        title,
        style = MaterialTheme.typography.labelSmall,
        fontWeight = FontWeight.SemiBold,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        modifier = Modifier.padding(start = 16.dp, end = 16.dp, top = 12.dp, bottom = 4.dp)
    )
}

@Composable
private fun ChapterHeaderItem(
    chapter: ChapterRow,
    canMoveUp: Boolean,
    canMoveDown: Boolean,
    canDissolve: Boolean,
    onRename: () -> Unit,
    onDetails: () -> Unit,
    onNewScene: () -> Unit,
    onNewChapterAfter: () -> Unit,
    onMoveUp: () -> Unit,
    onMoveDown: () -> Unit,
    onDissolve: () -> Unit
) {
    var menuOpen by remember { mutableStateOf(false) }
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(start = 16.dp, end = 6.dp, top = 10.dp, bottom = 2.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Text(
            chapter.title,
            style = MaterialTheme.typography.titleSmall,
            fontWeight = FontWeight.SemiBold,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.weight(1f),
            maxLines = 1,
            overflow = TextOverflow.Ellipsis
        )
        Box {
            IconButton(onClick = { menuOpen = true }, modifier = Modifier.size(32.dp)) {
                Icon(Icons.Default.MoreVert, contentDescription = "Kapitelmenü", modifier = Modifier.size(18.dp))
            }
            DropdownMenu(expanded = menuOpen, onDismissRequest = { menuOpen = false }) {
                DropdownMenuItem(text = { Text("Kapitel-Details …") }, onClick = { menuOpen = false; onDetails() })
                DropdownMenuItem(text = { Text("Kapitel umbenennen …") }, onClick = { menuOpen = false; onRename() })
                DropdownMenuItem(text = { Text("Neue Szene in diesem Kapitel") }, onClick = { menuOpen = false; onNewScene() })
                DropdownMenuItem(text = { Text("Neues Kapitel danach") }, onClick = { menuOpen = false; onNewChapterAfter() })
                if (canMoveUp) DropdownMenuItem(text = { Text("Kapitel nach oben") }, onClick = { menuOpen = false; onMoveUp() })
                if (canMoveDown) DropdownMenuItem(text = { Text("Kapitel nach unten") }, onClick = { menuOpen = false; onMoveDown() })
                if (canDissolve) {
                    HorizontalDivider()
                    DropdownMenuItem(text = { Text("Kapitel auflösen (Szenen bleiben)") }, onClick = { menuOpen = false; onDissolve() })
                }
            }
        }
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun SceneRowItem(
    scene: SceneRow,
    selected: Boolean,
    chapters: List<ChapterRow>,
    currentChapterId: String?,
    canMoveUp: Boolean,
    canMoveDown: Boolean,
    onSelect: () -> Unit,
    onDetails: () -> Unit,
    onRename: () -> Unit,
    onNewAfter: (() -> Unit)?,
    onMoveUp: () -> Unit,
    onMoveDown: () -> Unit,
    onMoveToChapter: (String) -> Unit,
    onMakePage: (PageKind) -> Unit,
    onDelete: () -> Unit
) {
    var menuOpen by remember { mutableStateOf(false) }
    val bg = if (selected) MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.55f) else Color.Transparent

    Box {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .background(bg)
                .combinedClickable(onClick = onSelect, onLongClick = { menuOpen = true })
                .padding(horizontal = 16.dp, vertical = 11.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            StatusDot(scene.status)
            Text(
                scene.title,
                style = MaterialTheme.typography.bodyMedium,
                fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Normal,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f)
            )
            Text(
                scene.words.toString(),
                style = MaterialTheme.typography.labelMedium,
                fontFamily = FontFamily.Monospace,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
        DropdownMenu(expanded = menuOpen, onDismissRequest = { menuOpen = false }) {
            DropdownMenuItem(text = { Text("Details …") }, leadingIcon = { Icon(Icons.Default.Info, null) }, onClick = { menuOpen = false; onDetails() })
            DropdownMenuItem(text = { Text("Umbenennen …") }, leadingIcon = { Icon(Icons.Default.Edit, null) }, onClick = { menuOpen = false; onRename() })
            if (onNewAfter != null) {
                DropdownMenuItem(text = { Text("Neue Szene danach") }, onClick = { menuOpen = false; onNewAfter() })
            }
            if (canMoveUp) DropdownMenuItem(text = { Text("Nach oben") }, onClick = { menuOpen = false; onMoveUp() })
            if (canMoveDown) DropdownMenuItem(text = { Text("Nach unten") }, onClick = { menuOpen = false; onMoveDown() })
            chapters.filter { it.id != currentChapterId }.forEach { target ->
                DropdownMenuItem(
                    text = { Text("Verschieben nach „${target.title}“") },
                    onClick = { menuOpen = false; onMoveToChapter(target.id) }
                )
            }
            DropdownMenuItem(text = { Text("Zur Widmung / Buchseite machen") }, onClick = { menuOpen = false; onMakePage(PageKind.DEDICATION) })
            HorizontalDivider()
            DropdownMenuItem(
                text = { Text("Szene löschen …", color = MaterialTheme.colorScheme.error) },
                leadingIcon = { Icon(Icons.Default.Delete, null, tint = MaterialTheme.colorScheme.error) },
                onClick = { menuOpen = false; onDelete() }
            )
        }
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun PageRowItem(
    page: PageRow,
    selected: Boolean,
    onSelect: () -> Unit,
    onRename: () -> Unit,
    onDetails: () -> Unit,
    onMoveUp: () -> Unit,
    onMoveDown: () -> Unit,
    onDelete: () -> Unit
) {
    var menuOpen by remember { mutableStateOf(false) }
    val bg = if (selected) MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.55f) else Color.Transparent

    Box {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .background(bg)
                .combinedClickable(onClick = onSelect, onLongClick = { menuOpen = true })
                .padding(horizontal = 16.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Icon(Icons.Default.Description, null, modifier = Modifier.size(16.dp), tint = MaterialTheme.colorScheme.onSurfaceVariant)
            Text(
                page.scene.title,
                style = MaterialTheme.typography.bodyMedium,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f)
            )
            Text(page.kind.label, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        DropdownMenu(expanded = menuOpen, onDismissRequest = { menuOpen = false }) {
            DropdownMenuItem(text = { Text("Details …") }, onClick = { menuOpen = false; onDetails() })
            DropdownMenuItem(text = { Text("Umbenennen …") }, onClick = { menuOpen = false; onRename() })
            DropdownMenuItem(text = { Text("Nach oben") }, onClick = { menuOpen = false; onMoveUp() })
            DropdownMenuItem(text = { Text("Nach unten") }, onClick = { menuOpen = false; onMoveDown() })
            HorizontalDivider()
            DropdownMenuItem(
                text = { Text("Seite löschen …", color = MaterialTheme.colorScheme.error) },
                onClick = { menuOpen = false; onDelete() }
            )
        }
    }
}

@Composable
fun StatusDot(status: SceneStatus?) {
    val color = when (status) {
        SceneStatus.DRAFT -> ZadurColors.StatusDraft
        SceneStatus.REVISED -> ZadurColors.StatusRevised
        SceneStatus.DONE -> ZadurColors.StatusDone
        null -> MaterialTheme.colorScheme.outlineVariant
    }
    Box(
        modifier = Modifier
            .size(9.dp)
            .clip(CircleShape)
            .background(color)
    )
}

@Composable
private fun SearchResultsList(vm: ZadurViewModel) {
    val matches = vm.bookSearch.matches
    Column(modifier = Modifier.fillMaxSize()) {
        Text(
            vm.bookSearch.status(vm.currentMatchIndex),
            style = MaterialTheme.typography.labelMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.padding(horizontal = 16.dp, vertical = 4.dp)
        )
        LazyColumn(modifier = Modifier.fillMaxSize()) {
            items(matches.indices.toList()) { idx ->
                val m = matches[idx]
                val sceneTitle = vm.sceneTitleById(m.sceneId)
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clickable { vm.jumpToSearchMatch(idx) }
                        .padding(horizontal = 16.dp, vertical = 8.dp)
                ) {
                    Text(sceneTitle, style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.primary)
                    Text("Treffer #${idx + 1} (Position ${m.range.from})", style = MaterialTheme.typography.bodySmall)
                }
                HorizontalDivider()
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun SceneEditorPane(vm: ZadurViewModel, isCompact: Boolean, isDark: Boolean) {
    val sceneId = vm.selectedSceneId
    var overflowOpen by remember { mutableStateOf(false) }
    var replaceAllConfirm by remember { mutableStateOf(false) }
    val density = LocalDensity.current

    if (sceneId == null) {
        Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
            Text("Wähle links eine Szene aus oder lege eine neue an.", color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        return
    }

    val sceneTitle = vm.sceneTitleById(sceneId)

    Scaffold(
        topBar = {
            TopAppBar(
                navigationIcon = {
                    if (isCompact) {
                        IconButton(onClick = {
                            vm.editor.hideKeyboard()
                            vm.selectScene(null)
                        }) {
                            Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Inhalt")
                        }
                    }
                },
                title = {
                    Text(
                        sceneTitle,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        fontWeight = FontWeight.Medium
                    )
                },
                actions = {
                    IconButton(enabled = !vm.busy, onClick = { vm.saveVersion() }) {
                        Icon(Icons.Default.CheckCircle, contentDescription = "Version sichern")
                    }
                    IconButton(enabled = !vm.busy, onClick = { vm.sync() }) {
                        Icon(
                            if (vm.hasServer) Icons.Default.Sync else Icons.Default.CloudUpload,
                            contentDescription = "Abgleichen"
                        )
                    }
                    IconButton(enabled = !vm.busy, onClick = { vm.openVerlauf() }) {
                        Icon(Icons.Default.History, contentDescription = "Verlauf")
                    }
                    if (!isCompact) {
                        IconButton(onClick = { vm.openWiki() }) {
                            Icon(Icons.AutoMirrored.Filled.MenuBook, contentDescription = "Wiki")
                        }
                        IconButton(onClick = { vm.openComments() }) {
                            Icon(Icons.AutoMirrored.Filled.Comment, contentDescription = "Kommentare")
                        }
                        IconButton(onClick = { vm.openDetails(sceneId = sceneId) }) {
                            Icon(Icons.Default.Info, contentDescription = "Details")
                        }
                    }
                    Box {
                        IconButton(onClick = { overflowOpen = true }) {
                            Icon(Icons.Default.MoreVert, contentDescription = "Mehr")
                        }
                        DropdownMenu(expanded = overflowOpen, onDismissRequest = { overflowOpen = false }) {
                            if (isCompact) {
                                DropdownMenuItem(text = { Text("Wiki") }, leadingIcon = { Icon(Icons.AutoMirrored.Filled.MenuBook, null) }, onClick = { overflowOpen = false; vm.openWiki() })
                                DropdownMenuItem(text = { Text("Kommentare & TODOs") }, leadingIcon = { Icon(Icons.AutoMirrored.Filled.Comment, null) }, onClick = { overflowOpen = false; vm.openComments() })
                                DropdownMenuItem(text = { Text("Szenen-Details …") }, leadingIcon = { Icon(Icons.Default.Info, null) }, onClick = { overflowOpen = false; vm.openDetails(sceneId = sceneId) })
                                DropdownMenuItem(text = { Text("Feedback") }, leadingIcon = { Icon(Icons.Default.Inbox, null) }, onClick = { overflowOpen = false; vm.openFeedback() })
                                HorizontalDivider()
                            }
                            DropdownMenuItem(
                                text = { Text("Suchen & Ersetzen") },
                                leadingIcon = { Icon(Icons.Default.Search, null) },
                                onClick = { overflowOpen = false; vm.searchActive = !vm.searchActive }
                            )
                            DropdownMenuItem(text = { Text("Text größer (+10 %)") }, onClick = { overflowOpen = false; vm.stepTextScale(0.1f) })
                            DropdownMenuItem(text = { Text("Text kleiner (-10 %)") }, onClick = { overflowOpen = false; vm.stepTextScale(-0.1f) })
                            HorizontalDivider()
                            DropdownMenuItem(text = { Text("Exportieren …") }, onClick = { overflowOpen = false; vm.openExport() })
                        }
                    }
                },
                colors = TopAppBarDefaults.topAppBarColors(containerColor = MaterialTheme.colorScheme.background)
            )
        }
    ) { padding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(padding)
                .imePadding()
                .background(MaterialTheme.colorScheme.background)
        ) {
            if (vm.searchActive) {
                FindAndReplaceBar(vm = vm, onAskReplaceAll = { replaceAllConfirm = true })
            }

            BoxWithConstraints(modifier = Modifier.weight(1f).fillMaxWidth()) {
                val widthDp = maxWidth.value
                val fontScale = density.fontScale
                LaunchedEffect(widthDp, fontScale, vm.textScale, isDark) {
                    vm.editor.fitLayout(widthDp, fontScale, vm.textScale, isDark)
                }

                AndroidView(
                    factory = { viewContext ->
                        vm.editor.attachActivityContext(viewContext)
                        val wv = vm.editor.webView
                        (wv.parent as? ViewGroup)?.removeView(wv)
                        wv
                    },
                    update = { wv ->
                        wv.isEnabled = !vm.editorLocked
                    },
                    modifier = Modifier.fillMaxSize()
                )
                DisposableEffect(Unit) {
                    onDispose {
                        vm.editor.detachActivityContext()
                    }
                }
            }

            // Format & Spelling accessory bar pinned above the keyboard
            EditorAccessoryBar(vm = vm)
        }
    }

    if (replaceAllConfirm) {
        AlertDialog(
            onDismissRequest = { replaceAllConfirm = false },
            title = { Text("Alle ersetzen?") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(vm.bookSearch.replaceAllQuestion(vm.replaceQuery))
                    Text(BookSearch.REPLACE_ALL_EXPLANATION, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            },
            confirmButton = {
                Button(onClick = { replaceAllConfirm = false; vm.replaceAllMatches() }) { Text("Alle ersetzen") }
            },
            dismissButton = {
                TextButton(onClick = { replaceAllConfirm = false }) { Text("Abbrechen") }
            }
        )
    }
}

@Composable
private fun FindAndReplaceBar(vm: ZadurViewModel, onAskReplaceAll: () -> Unit) {
    Surface(tonalElevation = 2.dp, modifier = Modifier.fillMaxWidth()) {
        Column(modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                OutlinedTextField(
                    value = vm.searchQuery,
                    onValueChange = { vm.updateSearch(it) },
                    placeholder = { Text("Suchen") },
                    singleLine = true,
                    modifier = Modifier.weight(1f)
                )
                Text(vm.bookSearch.status(vm.currentMatchIndex), style = MaterialTheme.typography.labelSmall)
                IconButton(onClick = { vm.stepSearchMatch(false) }, modifier = Modifier.size(34.dp)) {
                    Icon(Icons.Default.KeyboardArrowUp, contentDescription = "Vorheriger")
                }
                IconButton(onClick = { vm.stepSearchMatch(true) }, modifier = Modifier.size(34.dp)) {
                    Icon(Icons.Default.KeyboardArrowDown, contentDescription = "Nächster")
                }
                IconButton(onClick = { vm.closeSearch() }, modifier = Modifier.size(34.dp)) {
                    Icon(Icons.Default.Close, contentDescription = "Schließen")
                }
            }
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                OutlinedTextField(
                    value = vm.replaceQuery,
                    onValueChange = { vm.replaceQuery = it },
                    placeholder = { Text("Ersetzen durch") },
                    singleLine = true,
                    modifier = Modifier.weight(1f)
                )
                TextButton(enabled = vm.currentMatchIndex != null, onClick = { vm.replaceCurrentMatch() }) { Text("Ersetzen") }
                TextButton(enabled = vm.bookSearch.matches.isNotEmpty(), onClick = onAskReplaceAll) { Text("Alle") }
            }
        }
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun EditorAccessoryBar(vm: ZadurViewModel) {
    val editor = vm.editor
    var addToWikiMenu by remember { mutableStateOf(false) }

    Surface(tonalElevation = 3.dp, modifier = Modifier.fillMaxWidth().navigationBarsPadding()) {
        Column {
            editor.spellingAtCursor?.let { help ->
                SpellingBarRow(vm = vm, help = help)
                HorizontalDivider()
            }
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 6.dp, vertical = 4.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                FormatIconBtn(
                    icon = Icons.Default.FormatItalic,
                    label = "Kursiv",
                    active = EditorFormat.ITALIC in editor.activeFormats,
                    onClick = { vm.formatEditor(EditorFormat.ITALIC) }
                )
                FormatIconBtn(
                    icon = Icons.Default.FormatBold,
                    label = "Fett",
                    active = EditorFormat.BOLD in editor.activeFormats,
                    onClick = { vm.formatEditor(EditorFormat.BOLD) }
                )
                FormatIconBtn(
                    icon = Icons.Default.FormatQuote,
                    label = "Zitat",
                    active = EditorFormat.QUOTE in editor.activeFormats,
                    onClick = { vm.formatEditor(EditorFormat.QUOTE) }
                )
                // Tap: Comment, Long-press: TODO
                Box(
                    modifier = Modifier
                        .size(40.dp)
                        .clip(RoundedCornerShape(8.dp))
                        .combinedClickable(
                            onClick = { vm.formatEditor(EditorFormat.COMMENT) },
                            onLongClick = { vm.insertTodoInEditor() }
                        ),
                    contentAlignment = Alignment.Center
                ) {
                    Icon(Icons.AutoMirrored.Filled.Comment, contentDescription = "Kommentar (lang drücken: TODO)", modifier = Modifier.size(20.dp))
                }

                // Wiki chip at cursor OR "Ins Wiki" for selected text
                val wiki = editor.wikiAtCursor
                if (wiki != null) {
                    Spacer(Modifier.width(4.dp))
                    AssistChip(
                        onClick = { vm.openWiki(wiki.id) },
                        label = { Text(wiki.title, maxLines = 1, overflow = TextOverflow.Ellipsis) },
                        leadingIcon = { Icon(Icons.AutoMirrored.Filled.MenuBook, null, modifier = Modifier.size(16.dp)) }
                    )
                } else if (editor.selectionForWiki.isNotEmpty()) {
                    val sel = editor.selectionForWiki
                    Spacer(Modifier.width(4.dp))
                    Box {
                        AssistChip(
                            onClick = { addToWikiMenu = true },
                            label = { Text("Ins Wiki") },
                            leadingIcon = { Icon(Icons.AutoMirrored.Filled.MenuBook, null, modifier = Modifier.size(16.dp)) }
                        )
                        DropdownMenu(expanded = addToWikiMenu, onDismissRequest = { addToWikiMenu = false }) {
                            WikiKind.entries.forEach { kind ->
                                DropdownMenuItem(
                                    text = { Text("„$sel“ als ${kind.label}") },
                                    onClick = {
                                        addToWikiMenu = false
                                        vm.createWikiEntry(sel, kind)
                                    }
                                )
                            }
                        }
                    }
                }

                Spacer(Modifier.weight(1f))
                IconButton(onClick = { editor.hideKeyboard() }, modifier = Modifier.size(40.dp)) {
                    Icon(Icons.Default.KeyboardHide, contentDescription = "Tastatur ausblenden", modifier = Modifier.size(20.dp))
                }
            }
        }
    }
}

@Composable
private fun FormatIconBtn(
    icon: androidx.compose.ui.graphics.vector.ImageVector,
    label: String,
    active: Boolean,
    onClick: () -> Unit
) {
    val bg = if (active) MaterialTheme.colorScheme.primaryContainer else Color.Transparent
    val tint = if (active) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurface
    Box(
        modifier = Modifier
            .size(40.dp)
            .clip(RoundedCornerShape(8.dp))
            .background(bg)
            .clickable(onClick = onClick),
        contentAlignment = Alignment.Center
    ) {
        Icon(icon, contentDescription = label, tint = tint, modifier = Modifier.size(20.dp))
    }
}

@Composable
private fun SpellingBarRow(vm: ZadurViewModel, help: SpellingHelp) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .horizontalScroll(rememberScrollState())
            .padding(horizontal = 10.dp, vertical = 4.dp),
        horizontalArrangement = Arrangement.spacedBy(6.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        help.suggestions.take(3).forEach { suggestion ->
            AssistChip(
                onClick = { vm.replaceMarkedWord(help, suggestion) },
                label = { Text(suggestion, fontWeight = FontWeight.Medium) }
            )
        }
        if (help.reason != null) {
            Text(help.reason, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        TextButton(onClick = { vm.allowWordInBook(help.word) }) { Text("Erlauben") }
        TextButton(onClick = { vm.ignoreWordForSession(help.word) }) { Text("Ignorieren") }
    }
}
