package de.zadur.android.ui.sheets

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Description
import androidx.compose.material.icons.filled.Search
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.AssistChip
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.SegmentedButton
import androidx.compose.material3.SegmentedButtonDefaults
import androidx.compose.material3.SingleChoiceSegmentedButtonRow
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import de.zadur.android.ui.ZadurViewModel
import de.zadur.core.model.CriticMarkup
import de.zadur.core.model.Fact
import de.zadur.core.model.FeedbackEntry
import de.zadur.core.model.NoteItem
import de.zadur.core.model.WikiEntry
import de.zadur.core.model.WikiKind
import java.time.format.DateTimeFormatter

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun WikiSheet(vm: ZadurViewModel, onDismiss: () -> Unit) {
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    var search by remember { mutableStateOf("") }
    var creatingNew by remember { mutableStateOf(false) }

    val selectedEntry = vm.wikiEntries.firstOrNull { it.id == vm.selectedWikiEntryId }

    ModalBottomSheet(onDismissRequest = onDismiss, sheetState = sheetState) {
        Column(modifier = Modifier.fillMaxWidth().height(600.dp)) {
            if (selectedEntry != null) {
                WikiEntryEditor(
                    vm = vm,
                    entry = selectedEntry,
                    onBack = { vm.selectedWikiEntryId = null }
                )
            } else {
                Row(
                    modifier = Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 4.dp),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text("Wiki & Notizen", style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.SemiBold)
                    IconButton(onClick = { creatingNew = true }) {
                        Icon(Icons.Default.Add, contentDescription = "Neuer Eintrag")
                    }
                }
                OutlinedTextField(
                    value = search,
                    onValueChange = { search = it },
                    placeholder = { Text("Im Wiki suchen") },
                    leadingIcon = { Icon(Icons.Default.Search, null, modifier = Modifier.size(18.dp)) },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 6.dp)
                )

                val filtered = vm.wikiEntries.filter { e ->
                    search.isBlank() || e.title.contains(search, true) || e.aliases.any { it.contains(search, true) } || e.body.contains(search, true)
                }

                if (filtered.isEmpty()) {
                    Text(
                        "Noch keine Wiki-Einträge. Tippe auf +, um Figuren, Orte, Begriffe oder Notizen festzuhalten.",
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(20.dp)
                    )
                } else {
                    LazyColumn(modifier = Modifier.fillMaxSize()) {
                        WikiKind.entries.forEach { kind ->
                            val group = filtered.filter { it.kind == kind }
                            if (group.isNotEmpty()) {
                                item(key = "hdr-${kind.rawValue}") {
                                    Text(
                                        kind.plural.uppercase(),
                                        style = MaterialTheme.typography.labelSmall,
                                        fontWeight = FontWeight.Bold,
                                        color = MaterialTheme.colorScheme.primary,
                                        modifier = Modifier.padding(start = 20.dp, end = 20.dp, top = 12.dp, bottom = 4.dp)
                                    )
                                }
                                items(group, key = { it.id }) { entry ->
                                    Column(
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .clickable { vm.selectedWikiEntryId = entry.id }
                                            .padding(horizontal = 20.dp, vertical = 10.dp)
                                    ) {
                                        Text(entry.title, style = MaterialTheme.typography.bodyLarge, fontWeight = FontWeight.Medium)
                                        if (entry.summary.isNotEmpty()) {
                                            Text(
                                                entry.summary,
                                                style = MaterialTheme.typography.bodySmall,
                                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                                maxLines = 2,
                                                overflow = TextOverflow.Ellipsis
                                            )
                                        }
                                    }
                                    HorizontalDivider()
                                }
                            }
                        }
                    }
                }
            }
        }
    }

    if (creatingNew) {
        var newTitle by remember { mutableStateOf("") }
        var newKind by remember { mutableStateOf(WikiKind.CHARACTER) }
        AlertDialog(
            onDismissRequest = { creatingNew = false },
            title = { Text("Neuer Wiki-Eintrag") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    OutlinedTextField(
                        value = newTitle,
                        onValueChange = { newTitle = it },
                        label = { Text("Name") },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth()
                    )
                    SingleChoiceSegmentedButtonRow(modifier = Modifier.fillMaxWidth()) {
                        WikiKind.entries.forEachIndexed { idx, kind ->
                            SegmentedButton(
                                selected = newKind == kind,
                                onClick = { newKind = kind },
                                shape = SegmentedButtonDefaults.itemShape(idx, WikiKind.entries.size)
                            ) { Text(kind.label, maxLines = 1) }
                        }
                    }
                }
            },
            confirmButton = {
                Button(enabled = newTitle.isNotBlank(), onClick = {
                    creatingNew = false
                    vm.createWikiEntry(newTitle, newKind)
                }) { Text("Anlegen") }
            },
            dismissButton = { TextButton(onClick = { creatingNew = false }) { Text("Abbrechen") } }
        )
    }
}

@Composable
private fun WikiEntryEditor(
    vm: ZadurViewModel,
    entry: WikiEntry,
    onBack: () -> Unit
) {
    var title by remember(entry.id) { mutableStateOf(entry.title) }
    var kind by remember(entry.id) { mutableStateOf(entry.kind) }
    var aliasesText by remember(entry.id) { mutableStateOf(entry.aliases.joinToString(", ")) }
    var notMeantText by remember(entry.id) { mutableStateOf(entry.notMeant.joinToString(", ")) }
    var facts by remember(entry.id) { mutableStateOf(entry.facts) }
    var body by remember(entry.id) { mutableStateOf(entry.body) }
    var newFactKey by remember { mutableStateOf("") }
    var newFactVal by remember { mutableStateOf("") }
    var confirmDelete by remember { mutableStateOf(false) }

    val appearances = remember(entry.id, entry.names, entry.notMeant) { vm.wikiAppearances(entry) }

    fun saveNow() {
        vm.saveWikiEntry(
            entry.copy(
                title = title.trim().ifEmpty { entry.title },
                kind = kind,
                aliases = aliasesText.split(',').map { it.trim() }.filter { it.isNotEmpty() },
                notMeant = notMeantText.split(',').map { it.trim() }.filter { it.isNotEmpty() },
                facts = facts.filter { it.key.isNotBlank() && it.value.isNotBlank() },
                body = body
            )
        )
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 20.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
            TextButton(onClick = { saveNow(); onBack() }) { Text("← Übersicht") }
            Row {
                IconButton(onClick = { confirmDelete = true }) {
                    Icon(Icons.Default.Delete, contentDescription = "Löschen", tint = MaterialTheme.colorScheme.error)
                }
                Button(onClick = { saveNow(); vm.showStatus("Wiki gespeichert") }) { Text("Sichern") }
            }
        }

        OutlinedTextField(value = title, onValueChange = { title = it }, label = { Text("Name") }, singleLine = true, modifier = Modifier.fillMaxWidth())
        SingleChoiceSegmentedButtonRow(modifier = Modifier.fillMaxWidth()) {
            WikiKind.entries.forEachIndexed { idx, k ->
                SegmentedButton(
                    selected = kind == k,
                    onClick = { kind = k },
                    shape = SegmentedButtonDefaults.itemShape(idx, WikiKind.entries.size)
                ) { Text(k.label, maxLines = 1) }
            }
        }
        if (kind == WikiKind.NOTE) {
            OutlinedTextField(value = body, onValueChange = { body = it }, label = { Text("Notiz") }, minLines = 5, modifier = Modifier.fillMaxWidth())
        }
        OutlinedTextField(value = aliasesText, onValueChange = { aliasesText = it }, label = { Text("Weitere Namen (kommagetrennt)") }, singleLine = true, modifier = Modifier.fillMaxWidth())
        OutlinedTextField(value = notMeantText, onValueChange = { notMeantText = it }, label = { Text("Nicht gemeint (z. B. Andreas für Andrea)") }, singleLine = true, modifier = Modifier.fillMaxWidth())

        Text("Fakten", style = MaterialTheme.typography.titleSmall, color = MaterialTheme.colorScheme.primary)
        facts.forEachIndexed { idx, f ->
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                OutlinedTextField(
                    value = f.value,
                    onValueChange = { v -> facts = facts.toMutableList().also { it[idx] = f.copy(value = v) } },
                    label = { Text(f.key) },
                    singleLine = true,
                    modifier = Modifier.weight(1f)
                )
                f.linkedTitle?.let { targetName ->
                    val target = vm.wikiEntries.firstOrNull { targetName in it.names }
                    if (target != null) {
                        TextButton(onClick = { saveNow(); vm.selectedWikiEntryId = target.id }) { Text("→") }
                    }
                }
                IconButton(onClick = { facts = facts.toMutableList().also { it.removeAt(idx) } }) {
                    Icon(Icons.Default.Delete, null, modifier = Modifier.size(18.dp))
                }
            }
        }
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            OutlinedTextField(value = newFactKey, onValueChange = { newFactKey = it }, placeholder = { Text("Feld") }, singleLine = true, modifier = Modifier.weight(0.42f))
            OutlinedTextField(value = newFactVal, onValueChange = { newFactVal = it }, placeholder = { Text("Wert") }, singleLine = true, modifier = Modifier.weight(0.58f))
            IconButton(
                enabled = newFactKey.isNotBlank() && newFactVal.isNotBlank(),
                onClick = {
                    facts = facts + Fact(newFactKey.trim(), newFactVal.trim())
                    newFactKey = ""
                    newFactVal = ""
                }
            ) { Icon(Icons.Default.Add, contentDescription = "Fakt hinzufügen") }
        }

        if (kind != WikiKind.NOTE) {
            OutlinedTextField(value = body, onValueChange = { body = it }, label = { Text("Beschreibung & Notizen") }, minLines = 4, modifier = Modifier.fillMaxWidth())
        }

        if (appearances.isNotEmpty()) {
            Text("Kommt vor in", style = MaterialTheme.typography.titleSmall, color = MaterialTheme.colorScheme.primary)
            appearances.forEach { (sid, sceneTitle, count) ->
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clickable { saveNow(); vm.jumpToWikiMention(entry, sid) }
                        .padding(vertical = 8.dp),
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Text(sceneTitle, style = MaterialTheme.typography.bodyMedium)
                    Text("$count×", style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
                HorizontalDivider()
            }
        }
        Spacer(Modifier.height(24.dp))
    }

    if (confirmDelete) {
        AlertDialog(
            onDismissRequest = { confirmDelete = false },
            title = { Text("„${entry.title}“ löschen?") },
            text = { Text("Der Eintrag wird aus dem Wiki entfernt. Gesicherte Versionen bleiben im Verlauf erhalten.") },
            confirmButton = {
                Button(
                    onClick = { confirmDelete = false; vm.deleteWikiEntry(entry); onBack() },
                    colors = ButtonDefaults.buttonColors(containerColor = MaterialTheme.colorScheme.error)
                ) { Text("Löschen") }
            },
            dismissButton = { TextButton(onClick = { confirmDelete = false }) { Text("Abbrechen") } }
        )
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun CommentsSheet(vm: ZadurViewModel, onDismiss: () -> Unit) {
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    var filter by remember { mutableIntStateOf(0) } // 0 = Alle, 1 = Kommentare, 2 = TODOs
    val filtered = vm.allNotes.filter {
        when (filter) {
            1 -> it.kind == NoteItem.Kind.COMMENT
            2 -> it.kind == NoteItem.Kind.TODO
            else -> true
        }
    }
    val readerName = remember(vm.authorName, vm.manifest, vm.isOwnBook) {
        val m = vm.manifest
        if (m == null || vm.isOwnBook) null else CriticMarkup.commentAuthor(vm.authorName, m.authors)
    }

    ModalBottomSheet(onDismissRequest = onDismiss, sheetState = sheetState) {
        Column(modifier = Modifier.fillMaxWidth().height(560.dp)) {
            Row(
                modifier = Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 4.dp),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text("Kommentare & TODOs", style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.SemiBold)
                TextButton(onClick = { vm.openFeedback() }) { Text("Feedback") }
            }

            if (readerName != null) {
                Card(
                    colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.secondaryContainer),
                    modifier = Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 6.dp)
                ) {
                    Column(modifier = Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        Text(
                            "Neue Kommentare tragen deinen Namen (@$readerName: …), da das Buch von ${CriticMarkup.authorsLine(vm.manifest?.authors.orEmpty())} stammt.",
                            style = MaterialTheme.typography.bodySmall
                        )
                        TextButton(onClick = { vm.toggleOwnBook(true) }) { Text("Ja, es ist mein Buch (ohne Namen kommentieren)") }
                    }
                }
            }

            Row(
                modifier = Modifier.padding(horizontal = 20.dp, vertical = 6.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                listOf("Alle (${vm.allNotes.size})", "Kommentare", "TODOs").forEachIndexed { idx, label ->
                    FilterChip(selected = filter == idx, onClick = { filter = idx }, label = { Text(label) })
                }
            }

            if (filtered.isEmpty()) {
                Text(
                    "Keine Kommentare oder TODOs in diesem Buch.",
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(20.dp)
                )
            } else {
                LazyColumn(modifier = Modifier.fillMaxSize()) {
                    items(filtered, key = { it.id }) { note ->
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clickable { vm.jumpToNote(note) }
                                .padding(horizontal = 20.dp, vertical = 10.dp),
                            verticalArrangement = Arrangement.spacedBy(4.dp)
                        ) {
                            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.SpaceBetween, modifier = Modifier.fillMaxWidth()) {
                                val badge = when {
                                    note.kind == NoteItem.Kind.TODO -> "TODO · ${note.sceneTitle}"
                                    note.author != null -> "@${note.author} · ${note.sceneTitle}"
                                    else -> note.sceneTitle
                                }
                                Text(
                                    badge,
                                    style = MaterialTheme.typography.labelMedium,
                                    color = if (note.kind == NoteItem.Kind.TODO) MaterialTheme.colorScheme.tertiary else MaterialTheme.colorScheme.primary
                                )
                                TextButton(onClick = { vm.settleNote(note) }) {
                                    Text(if (note.kind == NoteItem.Kind.TODO) "Erledigt" else "Entfernen")
                                }
                            }
                            note.highlighted?.takeIf { it.isNotEmpty() }?.let { hl ->
                                Text(
                                    "„$hl“",
                                    style = MaterialTheme.typography.bodySmall,
                                    fontStyle = FontStyle.Italic,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    maxLines = 2,
                                    overflow = TextOverflow.Ellipsis
                                )
                            }
                            Text(note.text, style = MaterialTheme.typography.bodyMedium)
                        }
                        HorizontalDivider()
                    }
                }
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun FeedbackSheet(
    vm: ZadurViewModel,
    onDismiss: () -> Unit,
    onPickWordDocForFeedback: (refersTo: String?) -> Unit
) {
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    var addingNew by remember { mutableStateOf(false) }
    var selectedId by remember { mutableStateOf<String?>(null) }
    val selected = vm.feedbackEntries.firstOrNull { it.id == selectedId }
    val newestExport = remember(vm.milestones) { vm.milestones.firstOrNull()?.tag }

    ModalBottomSheet(onDismissRequest = onDismiss, sheetState = sheetState) {
        Column(modifier = Modifier.fillMaxWidth().height(600.dp)) {
            if (selected != null) {
                FeedbackDetailView(vm = vm, entry = selected, onBack = { selectedId = null })
            } else {
                Row(
                    modifier = Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 4.dp),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text("Feedback-Postfach", style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.SemiBold)
                    Row {
                        IconButton(onClick = { onPickWordDocForFeedback(newestExport) }) {
                            Icon(Icons.Default.Description, contentDescription = "Word-Datei importieren")
                        }
                        IconButton(onClick = { addingNew = true }) {
                            Icon(Icons.Default.Add, contentDescription = "Neues Feedback")
                        }
                    }
                }
                Row(
                    modifier = Modifier.padding(horizontal = 20.dp, vertical = 4.dp),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    OutlinedButton(onClick = { onPickWordDocForFeedback(newestExport) }) {
                        Icon(Icons.Default.Description, null, modifier = Modifier.size(16.dp))
                        Spacer(Modifier.width(6.dp))
                        Text("Word (.docx) importieren")
                    }
                    OutlinedButton(onClick = { addingNew = true }) {
                        Icon(Icons.Default.Add, null, modifier = Modifier.size(16.dp))
                        Spacer(Modifier.width(4.dp))
                        Text("Notiz")
                    }
                }

                if (vm.feedbackEntries.isEmpty()) {
                    Text(
                        "Hier sammelst du Rückmeldungen von Testlesenden – als Text oder direkt aus kommentierten Word-Dateien (.docx).",
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(20.dp)
                    )
                } else {
                    LazyColumn(modifier = Modifier.fillMaxSize()) {
                        items(vm.feedbackEntries, key = { it.id }) { entry ->
                            Column(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clickable { selectedId = entry.id }
                                    .padding(horizontal = 20.dp, vertical = 12.dp),
                                verticalArrangement = Arrangement.spacedBy(3.dp)
                            ) {
                                Row(horizontalArrangement = Arrangement.SpaceBetween, modifier = Modifier.fillMaxWidth()) {
                                    Text(
                                        entry.from.ifBlank { "Rückmeldung" },
                                        style = MaterialTheme.typography.bodyLarge,
                                        fontWeight = if (entry.isDone) FontWeight.Normal else FontWeight.SemiBold
                                    )
                                    Text(
                                        entry.received.format(DateTimeFormatter.ofPattern("dd.MM.yyyy")),
                                        style = MaterialTheme.typography.labelSmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant
                                    )
                                }
                                if (entry.wordComments.isNotEmpty()) {
                                    Text(
                                        "${entry.openComments.size} von ${entry.wordComments.size} Word-Kommentaren offen",
                                        style = MaterialTheme.typography.labelMedium,
                                        color = MaterialTheme.colorScheme.primary
                                    )
                                }
                                if (entry.text.isNotBlank()) {
                                    Text(
                                        entry.text.trim(),
                                        style = MaterialTheme.typography.bodySmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                        maxLines = 2,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                }
                            }
                            HorizontalDivider()
                        }
                    }
                }
            }
        }
    }

    if (addingNew) {
        var from by remember { mutableStateOf("") }
        var text by remember { mutableStateOf("") }
        AlertDialog(
            onDismissRequest = { addingNew = false },
            title = { Text("Neues Feedback") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedTextField(value = from, onValueChange = { from = it }, label = { Text("Von wem") }, singleLine = true, modifier = Modifier.fillMaxWidth())
                    OutlinedTextField(value = text, onValueChange = { text = it }, label = { Text("Rückmeldung") }, minLines = 4, modifier = Modifier.fillMaxWidth())
                }
            },
            confirmButton = {
                Button(enabled = from.isNotBlank() || text.isNotBlank(), onClick = {
                    addingNew = false
                    vm.addFeedbackEntry(from.ifBlank { "Rückmeldung" }, newestExport, text)
                }) { Text("Speichern") }
            },
            dismissButton = { TextButton(onClick = { addingNew = false }) { Text("Abbrechen") } }
        )
    }
}

@Composable
private fun FeedbackDetailView(
    vm: ZadurViewModel,
    entry: FeedbackEntry,
    onBack: () -> Unit
) {
    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 20.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
            TextButton(onClick = onBack) { Text("← Postfach") }
            Row {
                TextButton(onClick = { vm.toggleFeedbackDone(entry) }) {
                    Icon(Icons.Default.Check, null, modifier = Modifier.size(16.dp))
                    Spacer(Modifier.width(4.dp))
                    Text(if (entry.isDone) "Wieder öffnen" else "Erledigt")
                }
                IconButton(onClick = { vm.deleteFeedbackEntry(entry); onBack() }) {
                    Icon(Icons.Default.Delete, null, tint = MaterialTheme.colorScheme.error)
                }
            }
        }
        Text(entry.from.ifBlank { "Rückmeldung" }, style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.SemiBold)
        entry.refersTo?.let { Text("Bezieht sich auf: $it", style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.primary) }
        if (entry.text.isNotBlank()) {
            Text(entry.text.trim(), style = MaterialTheme.typography.bodyMedium)
        }

        if (entry.wordComments.isNotEmpty()) {
            HorizontalDivider()
            val openIndices = entry.wordComments.indices.filter { !entry.wordComments[it].placed }
            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                Text("Word-Kommentare (${entry.wordComments.size})", style = MaterialTheme.typography.titleSmall)
                if (openIndices.isNotEmpty()) {
                    Button(onClick = { vm.placeFeedbackComments(entry, openIndices) }) {
                        Text("Alle einfügen (${openIndices.size})")
                    }
                }
            }
            entry.wordComments.forEachIndexed { idx, wc ->
                Card(
                    colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerLow),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Column(modifier = Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        Row(horizontalArrangement = Arrangement.SpaceBetween, modifier = Modifier.fillMaxWidth()) {
                            Text(wc.author.ifBlank { entry.from }, style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.primary)
                            if (wc.placed) {
                                Text("Im Text ✓", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                            } else {
                                TextButton(onClick = { vm.placeFeedbackComments(entry, listOf(idx)) }) { Text("In Text einfügen") }
                            }
                        }
                        if (wc.anchor.isNotEmpty()) {
                            Text("„${wc.anchor}“", style = MaterialTheme.typography.bodySmall, fontStyle = FontStyle.Italic, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                        Text(wc.text, style = MaterialTheme.typography.bodyMedium)
                    }
                }
            }
        }
        Spacer(Modifier.height(24.dp))
    }
}
