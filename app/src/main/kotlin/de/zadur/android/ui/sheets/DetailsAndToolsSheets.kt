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
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.OpenInNew
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.ContentCopy
import androidx.compose.material.icons.filled.Science
import androidx.compose.material.icons.filled.Share
import androidx.compose.material.icons.filled.Verified
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.RadioButton
import androidx.compose.material3.SegmentedButton
import androidx.compose.material3.SegmentedButtonDefaults
import androidx.compose.material3.SingleChoiceSegmentedButtonRow
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import de.zadur.android.ui.ActiveSheet
import de.zadur.android.ui.ZadurViewModel
import de.zadur.core.backup.Backup
import de.zadur.core.export.ExportFormat
import de.zadur.core.export.ExportOptions
import de.zadur.core.git.BookVersions
import de.zadur.core.git.Experiment
import de.zadur.core.git.ExperimentChanges
import de.zadur.core.model.BookLicense
import de.zadur.core.model.ExportQuotes
import de.zadur.core.model.Fact
import de.zadur.core.model.QuoteStyle
import de.zadur.core.model.SceneStatus
import de.zadur.core.model.SpellingIssue
import kotlinx.coroutines.launch
import java.io.File
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale

private val backupDateFmt = DateTimeFormatter.ofPattern("dd.MM.yyyy, HH:mm", Locale.GERMAN)
    .withZone(ZoneId.systemDefault())

// ---- 1. Scene, Chapter & Part Details ----

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun DetailsSheet(vm: ZadurViewModel, onDismiss: () -> Unit) {
    val snap = vm.detailsSnapshot ?: return
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)

    var sceneTitle by remember(snap) { mutableStateOf(snap.scene?.title.orEmpty()) }
    var sceneStatus by remember(snap) { mutableStateOf(snap.scene?.status) }
    var sceneSynopsis by remember(snap) { mutableStateOf(snap.scene?.synopsis.orEmpty()) }
    var sceneFacts by remember(snap) { mutableStateOf(snap.factRows) }
    var extraFieldName by remember { mutableStateOf("") }

    var chapterTitle by remember(snap) { mutableStateOf(snap.chapter?.title.orEmpty()) }
    var chapterFacts by remember(snap) { mutableStateOf(snap.chapter?.facts.orEmpty()) }
    var partFacts by remember(snap) { mutableStateOf(snap.partFacts) }

    ModalBottomSheet(onDismissRequest = onDismiss, sheetState = sheetState) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 20.dp, vertical = 6.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                Text(if (snap.scene != null) "Szenen-Details" else "Kapitel-Details", style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.SemiBold)
                Button(onClick = {
                    if (snap.sceneId != null) {
                        vm.saveSceneDetails(snap.sceneId, sceneTitle, sceneStatus, sceneSynopsis, sceneFacts)
                    }
                    if (snap.chapterId != null || snap.partId != null) {
                        vm.saveChapterAndPartDetails(snap.chapterId, chapterTitle, chapterFacts, snap.partId, partFacts)
                    }
                    onDismiss()
                }) { Text("Speichern") }
            }

            if (snap.scene != null) {
                OutlinedTextField(value = sceneTitle, onValueChange = { sceneTitle = it }, label = { Text("Titel") }, singleLine = true, modifier = Modifier.fillMaxWidth())
                Text("Status", style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                SingleChoiceSegmentedButtonRow(modifier = Modifier.fillMaxWidth()) {
                    val opts: List<SceneStatus?> = listOf(null) + SceneStatus.entries
                    opts.forEachIndexed { idx, st ->
                        SegmentedButton(
                            selected = sceneStatus == st,
                            onClick = { sceneStatus = st },
                            shape = SegmentedButtonDefaults.itemShape(idx, opts.size)
                        ) { Text(st?.label ?: "–", maxLines = 1) }
                    }
                }
                OutlinedTextField(value = sceneSynopsis, onValueChange = { sceneSynopsis = it }, label = { Text("Zusammenfassung") }, minLines = 2, modifier = Modifier.fillMaxWidth())

                Text("Fakten der Szene", style = MaterialTheme.typography.titleSmall, color = MaterialTheme.colorScheme.primary)
                sceneFacts.forEachIndexed { idx, f ->
                    val inherited = snap.inheritedFacts[f.key]
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        OutlinedTextField(
                            value = f.value,
                            onValueChange = { v -> sceneFacts = sceneFacts.toMutableList().also { it[idx] = f.copy(value = v) } },
                            label = { Text(f.key) },
                            placeholder = if (inherited != null) { { Text(inherited) } } else null,
                            singleLine = true,
                            modifier = Modifier.weight(1f)
                        )
                        val wikiMatch = f.linkedTitle?.let { lt -> vm.wikiEntries.firstOrNull { lt in it.names } }
                            ?: vm.wikiEntries.firstOrNull { f.value.trim() in it.names }
                        if (wikiMatch != null) {
                            TextButton(onClick = { vm.openWiki(wikiMatch.id) }) { Text("Wiki →") }
                        }
                    }
                }
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedTextField(value = extraFieldName, onValueChange = { extraFieldName = it }, placeholder = { Text("Feld hinzufügen …") }, singleLine = true, modifier = Modifier.weight(1f))
                    IconButton(
                        enabled = extraFieldName.isNotBlank(),
                        onClick = {
                            sceneFacts = sceneFacts + Fact(extraFieldName.trim(), "")
                            extraFieldName = ""
                        }
                    ) { Icon(Icons.Default.Add, contentDescription = "Feld hinzufügen") }
                }
            }

            if (snap.chapter != null) {
                HorizontalDivider()
                Text("Kapitel", style = MaterialTheme.typography.titleSmall, color = MaterialTheme.colorScheme.primary)
                OutlinedTextField(value = chapterTitle, onValueChange = { chapterTitle = it }, label = { Text("Kapiteltitel") }, singleLine = true, modifier = Modifier.fillMaxWidth())
                val chKeys = vm.manifest?.sceneFactFields.orEmpty()
                chKeys.forEach { key ->
                    val curVal = chapterFacts.firstOrNull { it.key == key }?.value.orEmpty()
                    OutlinedTextField(
                        value = curVal,
                        onValueChange = { v -> chapterFacts = Fact.setting(key, v, chapterFacts) },
                        label = { Text("$key (Kapitel)") },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth()
                    )
                }
            }
            Spacer(Modifier.height(24.dp))
        }
    }
}

// ---- 2. Book Details & License ----

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun BookDetailsSheet(vm: ZadurViewModel, onDismiss: () -> Unit) {
    val m = vm.manifest ?: return
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)

    var title by remember(m) { mutableStateOf(m.title) }
    var authors by remember(m) { mutableStateOf(m.authors.joinToString(", ")) }
    var language by remember(m) { mutableStateOf(m.language) }
    var quotes by remember(m) { mutableStateOf(m.quoteStyle) }
    var yearText by remember(m) { mutableStateOf(m.year?.toString().orEmpty()) }
    var license by remember(m) { mutableStateOf(m.license) }
    var rights by remember(m) { mutableStateOf(m.rights.orEmpty()) }
    var wordGoalText by remember(m) { mutableStateOf(m.wordGoal?.toString().orEmpty()) }
    var factFieldsText by remember(m) { mutableStateOf(m.sceneFactFields.joinToString(", ")) }

    ModalBottomSheet(onDismissRequest = onDismiss, sheetState = sheetState) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 20.dp, vertical = 6.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                Text("Buch-Details", style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.SemiBold)
                Button(onClick = {
                    vm.updateBookDetails(
                        title = title,
                        authorsCsv = authors,
                        language = language,
                        quotes = quotes,
                        year = yearText.toIntOrNull(),
                        license = license,
                        rights = rights,
                        factFields = factFieldsText.split(','),
                        wordGoal = wordGoalText.toIntOrNull()
                    )
                    onDismiss()
                }) { Text("Speichern") }
            }

            OutlinedTextField(value = title, onValueChange = { title = it }, label = { Text("Titel") }, singleLine = true, modifier = Modifier.fillMaxWidth())
            OutlinedTextField(value = authors, onValueChange = { authors = it }, label = { Text("Autor:innen (kommagetrennt)") }, singleLine = true, modifier = Modifier.fillMaxWidth())
            Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                OutlinedTextField(value = language, onValueChange = { language = it }, label = { Text("Sprache (de / en)") }, singleLine = true, modifier = Modifier.weight(1f))
                OutlinedTextField(value = yearText, onValueChange = { yearText = it.filter { c -> c.isDigit() } }, label = { Text("Jahr") }, singleLine = true, keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number), modifier = Modifier.weight(1f))
            }

            Text("Anführungszeichen", style = MaterialTheme.typography.titleSmall, color = MaterialTheme.colorScheme.primary)
            QuoteStyle.entries.forEach { style ->
                Row(
                    modifier = Modifier.fillMaxWidth().clickable { quotes = style },
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    RadioButton(selected = quotes == style, onClick = { quotes = style })
                    Text(style.label, style = MaterialTheme.typography.bodyMedium)
                }
            }
            OutlinedButton(onClick = { vm.convertAllQuotesToStyle(quotes) }) {
                Text("Bestehende Anführungszeichen angleichen (${quotes.sample})")
            }

            HorizontalDivider()
            Text("Lizenz & Impressum", style = MaterialTheme.typography.titleSmall, color = MaterialTheme.colorScheme.primary)
            Row(modifier = Modifier.fillMaxWidth().clickable { license = null }, verticalAlignment = Alignment.CenterVertically) {
                RadioButton(selected = license == null, onClick = { license = null })
                Text("Alle Rechte vorbehalten", style = MaterialTheme.typography.bodyMedium)
            }
            BookLicense.known.forEach { k ->
                Row(modifier = Modifier.fillMaxWidth().clickable { license = k.id }, verticalAlignment = Alignment.CenterVertically) {
                    RadioButton(selected = license.equals(k.id, true), onClick = { license = k.id })
                    Column {
                        Text(k.short, style = MaterialTheme.typography.bodyMedium)
                        Text(k.german, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                }
            }
            OutlinedTextField(
                value = rights,
                onValueChange = { rights = it },
                label = { Text("Copyright-Hinweis (optional)") },
                placeholder = { Text(m.rightsStatement(java.time.Year.now().value)) },
                modifier = Modifier.fillMaxWidth()
            )
            OutlinedTextField(
                value = factFieldsText,
                onValueChange = { factFieldsText = it },
                label = { Text("Szenen-Faktenfelder (kommagetrennt)") },
                singleLine = true,
                modifier = Modifier.fillMaxWidth()
            )
            OutlinedTextField(
                value = wordGoalText,
                onValueChange = { wordGoalText = it.filter { c -> c.isDigit() } },
                label = { Text("Wortziel des Buchs") },
                singleLine = true,
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                modifier = Modifier.fillMaxWidth()
            )
            Spacer(Modifier.height(24.dp))
        }
    }
}

// ---- 3. Experiments & Milestones ----

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ExperimentsSheet(vm: ZadurViewModel, onDismiss: () -> Unit) {
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    var startingNew by remember { mutableStateOf(false) }
    var inspectingExp by remember { mutableStateOf<Experiment?>(null) }

    ModalBottomSheet(onDismissRequest = onDismiss, sheetState = sheetState) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 20.dp, vertical = 6.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            if (inspectingExp != null) {
                ExperimentAdoptView(vm = vm, exp = inspectingExp!!, onBack = { inspectingExp = null })
            } else {
                Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                    Text("Fassungen & Experimente", style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.SemiBold)
                    Button(onClick = { startingNew = true }) { Text("Neu") }
                }

                // Main branch card
                Card(
                    colors = CardDefaults.cardColors(
                        containerColor = if (!vm.isOnExperiment) MaterialTheme.colorScheme.primaryContainer else MaterialTheme.colorScheme.surfaceContainerLow
                    ),
                    modifier = Modifier.fillMaxWidth().clickable { vm.switchVersion("main") }
                ) {
                    Row(modifier = Modifier.padding(14.dp), verticalAlignment = Alignment.CenterVertically) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text(BookVersions.MAIN_VERSION_NAME, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
                            Text(if (!vm.isOnExperiment) "Aktuell geöffnet" else "Tippen zum Wechseln", style = MaterialTheme.typography.bodySmall)
                        }
                        if (!vm.isOnExperiment) Icon(Icons.Default.Check, null)
                    }
                }

                val activeExps = vm.experiments.filterNot { it.isShelved }
                val shelvedExps = vm.experiments.filter { it.isShelved }

                if (activeExps.isNotEmpty()) {
                    Text("Aktive Experimente", style = MaterialTheme.typography.titleSmall, color = MaterialTheme.colorScheme.primary)
                    activeExps.forEach { exp ->
                        val isOpen = vm.currentBranchRef == exp.branch
                        Card(
                            colors = CardDefaults.cardColors(
                                containerColor = if (isOpen) MaterialTheme.colorScheme.primaryContainer else MaterialTheme.colorScheme.surfaceContainerLow
                            ),
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Column(modifier = Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                                Row(verticalAlignment = Alignment.CenterVertically) {
                                    Icon(Icons.Default.Science, null, modifier = Modifier.size(18.dp), tint = MaterialTheme.colorScheme.primary)
                                    Spacer(Modifier.width(6.dp))
                                    Text(exp.name, style = MaterialTheme.typography.titleMedium, modifier = Modifier.weight(1f))
                                    if (isOpen) Icon(Icons.Default.Check, null)
                                }
                                Text(
                                    "${exp.ahead} eigene Version(en) · ${if (exp.isAdopted) "übernommen" else "offen"}",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                    if (!isOpen && exp.isZadurBook) {
                                        OutlinedButton(onClick = { vm.switchVersion(exp.branch) }) { Text("Öffnen") }
                                    }
                                    Button(onClick = { inspectingExp = exp }) { Text("Übernehmen …") }
                                    TextButton(onClick = { vm.shelveExperiment(exp.branch) }) { Text("Zurücklegen") }
                                }
                            }
                        }
                    }
                }

                if (shelvedExps.isNotEmpty()) {
                    Text("Zurückgelegt", style = MaterialTheme.typography.titleSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    shelvedExps.forEach { exp ->
                        Row(
                            modifier = Modifier.fillMaxWidth().padding(vertical = 6.dp),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Text(exp.name, style = MaterialTheme.typography.bodyMedium)
                            TextButton(onClick = { vm.unshelveExperiment(exp.branch) }) { Text("Wieder hervorholen") }
                        }
                        HorizontalDivider()
                    }
                }
            }
            Spacer(Modifier.height(24.dp))
        }
    }

    if (startingNew) {
        var name by remember { mutableStateOf("") }
        var carry by remember { mutableStateOf(false) }
        AlertDialog(
            onDismissRequest = { startingNew = false },
            title = { Text("Neues Experiment") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    OutlinedTextField(value = name, onValueChange = { name = it }, label = { Text("Name des Experiments") }, singleLine = true, modifier = Modifier.fillMaxWidth())
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Checkbox(checked = carry, onCheckedChange = { carry = it })
                        Text("Ungesicherte Änderungen mitnehmen", style = MaterialTheme.typography.bodySmall)
                    }
                }
            },
            confirmButton = {
                Button(enabled = name.isNotBlank(), onClick = {
                    startingNew = false
                    vm.startExperiment(name, carry)
                }) { Text("Starten") }
            },
            dismissButton = { TextButton(onClick = { startingNew = false }) { Text("Abbrechen") } }
        )
    }
}

@Composable
private fun ExperimentAdoptView(vm: ZadurViewModel, exp: Experiment, onBack: () -> Unit) {
    var changes by remember(exp.branch) { mutableStateOf<ExperimentChanges?>(null) }
    var selectedScenes by remember(exp.branch) { mutableStateOf<Set<String>>(emptySet()) }

    LaunchedEffect(exp.branch) {
        val c = vm.loadExperimentChanges(exp.branch)
        changes = c
        selectedScenes = c?.scenes?.filter { it.kind != ExperimentChanges.SceneChange.Kind.REMOVED }?.map { it.id }?.toSet().orEmpty()
    }

    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
        TextButton(onClick = onBack) { Text("← Experimente") }
        Text("„${exp.name}“ übernehmen", style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.SemiBold)
        val c = changes
        if (c == null) {
            CircularProgressIndicator()
        } else if (c.isEmpty) {
            Text("Dieses Experiment hat noch keine Änderungen gegenüber der Hauptfassung.", style = MaterialTheme.typography.bodyMedium)
        } else {
            c.scenes.forEach { sc ->
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    modifier = Modifier.fillMaxWidth()
                ) {
                    if (sc.kind != ExperimentChanges.SceneChange.Kind.REMOVED) {
                        Checkbox(
                            checked = sc.id in selectedScenes,
                            onCheckedChange = { checked ->
                                selectedScenes = if (checked) selectedScenes + sc.id else selectedScenes - sc.id
                            }
                        )
                    }
                    Column(modifier = Modifier.weight(1f)) {
                        Text(sc.title, style = MaterialTheme.typography.bodyMedium)
                        val kindText = when (sc.kind) {
                            ExperimentChanges.SceneChange.Kind.ADDED -> "Neu"
                            ExperimentChanges.SceneChange.Kind.EDITED -> "Bearbeitet"
                            ExperimentChanges.SceneChange.Kind.REMOVED -> "Entfernt"
                        }
                        Text("$kindText · ${if (sc.wordsDelta >= 0) "+${sc.wordsDelta}" else "${sc.wordsDelta}"} Wörter", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                }
            }
            Button(onClick = { vm.adoptAllFromExperiment(exp) }, modifier = Modifier.fillMaxWidth()) {
                Text("Alles in die Hauptfassung übernehmen")
            }
            if (selectedScenes.isNotEmpty()) {
                OutlinedButton(onClick = { vm.adoptSelectedScenesFromExperiment(exp, selectedScenes.toList()) }, modifier = Modifier.fillMaxWidth()) {
                    Text("Nur ausgewählte Szenen (${selectedScenes.size}) übernehmen")
                }
            }
        }
    }
}

@Composable
fun MilestoneDialog(vm: ZadurViewModel, onDismiss: () -> Unit) {
    var name by remember { mutableStateOf("") }
    var note by remember { mutableStateOf("") }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Meilenstein setzen") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedTextField(value = name, onValueChange = { name = it }, label = { Text("Name (z. B. An Testleser geschickt)") }, singleLine = true, modifier = Modifier.fillMaxWidth())
                OutlinedTextField(value = note, onValueChange = { note = it }, label = { Text("Notiz (optional)") }, minLines = 2, modifier = Modifier.fillMaxWidth())
            }
        },
        confirmButton = {
            Button(enabled = name.isNotBlank(), onClick = { vm.createMilestone(name, note) }) { Text("Setzen") }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Abbrechen") } }
    )
}

// ---- 4. Whole-book Spelling Review ----

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SpellingReviewSheet(vm: ZadurViewModel, onDismiss: () -> Unit) {
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    var selectedIssue by remember { mutableStateOf<SpellingIssue?>(null) }
    var replaceInput by remember { mutableStateOf("") }

    ModalBottomSheet(onDismissRequest = onDismiss, sheetState = sheetState) {
        Column(modifier = Modifier.fillMaxWidth().height(560.dp)) {
            Text("Rechtschreibung im ganzen Buch", style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.SemiBold, modifier = Modifier.padding(horizontal = 20.dp, vertical = 6.dp))

            when {
                vm.spellingCheckingBook -> {
                    Row(modifier = Modifier.padding(20.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                        CircularProgressIndicator(modifier = Modifier.size(20.dp), strokeWidth = 2.dp)
                        Text("Prüfe alle Szenen …")
                    }
                }
                selectedIssue != null -> {
                    val issue = selectedIssue!!
                    Column(modifier = Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(horizontal = 20.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                        TextButton(onClick = { selectedIssue = null }) { Text("← Alle Wörter") }
                        Text(issue.word, style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold)
                        Text(issue.frequency, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        issue.reason?.let { Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.primary) }
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            OutlinedButton(onClick = { vm.allowWordInBook(issue.word); selectedIssue = null }) { Text("Für Buch erlauben") }
                            TextButton(onClick = { vm.ignoreWordForSession(issue.word); selectedIssue = null }) { Text("Ignorieren") }
                        }
                        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            OutlinedTextField(
                                value = replaceInput,
                                onValueChange = { replaceInput = it },
                                label = { Text("Überall ersetzen durch") },
                                singleLine = true,
                                modifier = Modifier.weight(1f)
                            )
                            Button(enabled = replaceInput.isNotBlank(), onClick = {
                                vm.replaceSpellingEverywhere(issue, replaceInput)
                                selectedIssue = null
                            }) { Text("Ersetzen") }
                        }
                        HorizontalDivider()
                        issue.occurrences.forEach { occ ->
                            Column(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clickable {
                                        vm.activeSheet = ActiveSheet.NONE
                                        vm.selectScene(occ.sceneId, occ.range)
                                    }
                                    .padding(vertical = 8.dp)
                            ) {
                                Text(vm.sceneTitleById(occ.sceneId), style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.primary)
                                Text("${occ.excerpt.before}${issue.word}${occ.excerpt.after}", style = MaterialTheme.typography.bodySmall)
                            }
                            HorizontalDivider()
                        }
                    }
                }
                vm.spellingIssues.isEmpty() -> {
                    Text(
                        "Keine unbekannten Wörter oder Hinweise gefunden.",
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(20.dp)
                    )
                }
                else -> {
                    LazyColumn(modifier = Modifier.fillMaxSize()) {
                        items(vm.spellingIssues, key = { it.word }) { issue ->
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clickable {
                                        selectedIssue = issue
                                        replaceInput = issue.suggestion.orEmpty()
                                    }
                                    .padding(horizontal = 20.dp, vertical = 12.dp),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Column {
                                    Text(issue.word, style = MaterialTheme.typography.bodyLarge, fontWeight = FontWeight.Medium)
                                    Text(issue.reason ?: issue.frequency, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                                }
                                Text("${issue.occurrences.size}×", style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.primary)
                            }
                            HorizontalDivider()
                        }
                    }
                }
            }
        }
    }
}

// ---- 5. Proofs, Signing & Timestamps ----

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ProofsSheet(
    vm: ZadurViewModel,
    onDismiss: () -> Unit,
    onPickFileToVerify: () -> Unit,
    onShareProofZip: (File) -> Unit,
    lastFileCheckResult: String?
) {
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    val scope = rememberCoroutineScope()
    val clipboard = LocalClipboardManager.current
    var testResults by remember { mutableStateOf<List<Pair<String, String>>>(emptyList()) }
    var testing by remember { mutableStateOf(false) }

    ModalBottomSheet(onDismissRequest = onDismiss, sheetState = sheetState) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 20.dp, vertical = 6.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Icon(Icons.Default.Verified, null, tint = MaterialTheme.colorScheme.primary)
                Text("Signatur & Nachweise", style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.SemiBold)
            }
            Text(vm.proofSummaryText.ifEmpty { "Status wird geladen …" }, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)

            val pub = remember { vm.devicePublicKey() }
            Card(colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerLow), modifier = Modifier.fillMaxWidth()) {
                Column(modifier = Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Text("Geräteschlüssel (Ed25519)", style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.primary)
                    Text(pub.fingerprint, style = MaterialTheme.typography.bodySmall, fontFamily = FontFamily.Monospace)
                    OutlinedButton(onClick = {
                        clipboard.setText(AnnotatedString(pub.line))
                        vm.showStatus("Öffentlicher Schlüssel kopiert")
                    }) { Text("Öffentlichen Schlüssel kopieren") }
                }
            }

            Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
                Button(enabled = !vm.isStamping, onClick = { vm.stampCurrentVersionNow() }, modifier = Modifier.weight(1f)) {
                    Text(if (vm.isStamping) "Stemple …" else "Zeitstempel holen")
                }
                OutlinedButton(
                    enabled = !testing,
                    onClick = {
                        scope.launch {
                            testing = true
                            testResults = vm.testTimestampAuthorities().map { it.first.name to it.second }
                            testing = false
                        }
                    },
                    modifier = Modifier.weight(1f)
                ) { Text("Dienste testen") }
            }

            if (testResults.isNotEmpty()) {
                testResults.forEach { (name, res) ->
                    Text("$name: $res", style = MaterialTheme.typography.bodySmall)
                }
            }

            HorizontalDivider()
            OutlinedButton(onClick = onPickFileToVerify, modifier = Modifier.fillMaxWidth()) {
                Text("Exportierte Datei prüfen …")
            }
            if (!lastFileCheckResult.isNullOrBlank()) {
                Card(colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.secondaryContainer), modifier = Modifier.fillMaxWidth()) {
                    Text(lastFileCheckResult, style = MaterialTheme.typography.bodySmall, modifier = Modifier.padding(12.dp))
                }
            }

            Button(
                onClick = {
                    scope.launch {
                        val head = vm.bookVersionEntries.firstOrNull()?.commit?.hash ?: "HEAD"
                        val zip = vm.buildVersionProofZip(head)
                        if (zip != null) onShareProofZip(zip)
                    }
                },
                modifier = Modifier.fillMaxWidth()
            ) {
                Icon(Icons.Default.Share, null, modifier = Modifier.size(18.dp))
                Spacer(Modifier.width(8.dp))
                Text("Nachweis-Paket (.zip) für aktuelle Fassung erstellen")
            }
            Spacer(Modifier.height(24.dp))
        }
    }
}

// ---- 6. Save Copy & Backups ----

@Composable
fun SaveCopyDialog(vm: ZadurViewModel, onDismiss: () -> Unit) {
    var name by remember { mutableStateOf("${vm.bookTitle.orEmpty()} Kopie") }
    var disconnect by remember { mutableStateOf(true) }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Sichern unter …") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                OutlinedTextField(value = name, onValueChange = { name = it }, label = { Text("Name der Kopie") }, singleLine = true, modifier = Modifier.fillMaxWidth())
                if (vm.hasServer) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Switch(checked = disconnect, onCheckedChange = { disconnect = it })
                        Spacer(Modifier.width(8.dp))
                        Text("Server-Verbindung in der Kopie trennen", style = MaterialTheme.typography.bodySmall)
                    }
                }
                Text("Kopiert das gesamte Buch inklusive Historie, Wiki und Experimenten.", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        },
        confirmButton = {
            Button(enabled = name.isNotBlank() && !vm.busy, onClick = { vm.saveBookCopy(name, disconnect) }) { Text("Kopie anlegen") }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Abbrechen") } }
    )
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun BackupsSheet(
    vm: ZadurViewModel,
    onDismiss: () -> Unit,
    onShareFile: (File, String) -> Unit,
    onPickBackupFolder: () -> Unit,
    onPickBackupToRestore: () -> Unit
) {
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    ModalBottomSheet(onDismissRequest = onDismiss, sheetState = sheetState) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 20.dp, vertical = 6.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            Text("Backups", style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.SemiBold)
            Text(Backup.EXPLANATION, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
                Button(enabled = !vm.busy, onClick = { vm.createBackupNow() }, modifier = Modifier.weight(1f)) { Text("Jetzt sichern") }
                OutlinedButton(onClick = onPickBackupToRestore, modifier = Modifier.weight(1f)) { Text("Wiederherstellen …") }
            }
            OutlinedButton(onClick = onPickBackupFolder, modifier = Modifier.fillMaxWidth()) {
                Text(if (vm.backupTreeUri != null) "Zusätzlichen Backup-Ordner ändern …" else "Zusätzlichen Backup-Ordner (Cloud/SD) wählen …")
            }
            HorizontalDivider()
            if (vm.backupsList.isEmpty()) {
                Text("Noch keine Backups für dieses Buch.", style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
            } else {
                vm.backupsList.forEach { info ->
                    Row(
                        modifier = Modifier.fillMaxWidth().padding(vertical = 6.dp),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text(backupDateFmt.format(info.date), style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.Medium)
                            Text("${(info.size / 1024).coerceAtLeast(1)} KB · ${info.file.name}", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                        IconButton(onClick = { onShareFile(info.file, "application/zip") }) {
                            Icon(Icons.Default.Share, contentDescription = "Teilen")
                        }
                    }
                    HorizontalDivider()
                }
            }
            Spacer(Modifier.height(24.dp))
        }
    }
}

// ---- 7. Native Export ----

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ExportSheet(
    vm: ZadurViewModel,
    onDismiss: () -> Unit,
    onOpenFile: (File, String) -> Unit,
    onShareFile: (File, String) -> Unit
) {
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    var format by remember { mutableStateOf(ExportFormat.PDF_BOOK) }
    var quotes by remember(vm.manifest) { mutableStateOf(ExportQuotes.fromStyle(vm.manifest?.quoteStyle ?: QuoteStyle.GUILLEMETS)) }
    var sceneTitles by remember { mutableStateOf(false) }
    var wordComments by remember { mutableStateOf(true) }

    ModalBottomSheet(onDismissRequest = onDismiss, sheetState = sheetState) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 20.dp, vertical = 6.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            Text("Exportieren", style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.SemiBold)

            ExportFormat.entries.forEach { f ->
                Row(
                    modifier = Modifier.fillMaxWidth().clickable { format = f }.padding(vertical = 2.dp),
                    verticalAlignment = Alignment.Top
                ) {
                    RadioButton(selected = format == f, onClick = { format = f })
                    Column {
                        Text(f.label, style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.Medium)
                        Text(f.detail, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                }
            }

            HorizontalDivider()
            Text("Anführungszeichen", style = MaterialTheme.typography.titleSmall, color = MaterialTheme.colorScheme.primary)
            SingleChoiceSegmentedButtonRow(modifier = Modifier.fillMaxWidth()) {
                ExportQuotes.entries.forEachIndexed { idx, q ->
                    SegmentedButton(
                        selected = quotes == q,
                        onClick = { quotes = q },
                        shape = SegmentedButtonDefaults.itemShape(idx, ExportQuotes.entries.size)
                    ) { Text(q.style?.sample ?: "Wie Text", maxLines = 1) }
                }
            }

            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                Text("Szenentitel als Zwischenüberschriften", style = MaterialTheme.typography.bodyMedium, modifier = Modifier.weight(1f))
                Switch(checked = sceneTitles, onCheckedChange = { sceneTitles = it })
            }
            if (format.supportsWordComments) {
                Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                    Text("Kommentare & TODOs als Word-Kommentare", style = MaterialTheme.typography.bodyMedium, modifier = Modifier.weight(1f))
                    Switch(checked = wordComments, onCheckedChange = { wordComments = it })
                }
            }

            Button(
                enabled = !vm.busy,
                onClick = {
                    vm.exportBook(ExportOptions(format, quotes, wordComments, sceneTitles))
                },
                modifier = Modifier.fillMaxWidth()
            ) {
                if (vm.busy) {
                    CircularProgressIndicator(modifier = Modifier.size(18.dp), strokeWidth = 2.dp, color = MaterialTheme.colorScheme.onPrimary)
                    Spacer(Modifier.width(8.dp))
                }
                Text("Exportieren (${format.label})")
            }

            vm.lastExportResult?.let { result ->
                Card(colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.primaryContainer), modifier = Modifier.fillMaxWidth()) {
                    Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Text("Fertig: ${result.file.name}", style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold)
                        Text("${result.stamp.line} · ${(result.file.length() / 1024).coerceAtLeast(1)} KB", style = MaterialTheme.typography.bodySmall)
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            Button(onClick = { onOpenFile(result.file, result.format.mimeType) }, modifier = Modifier.weight(1f)) {
                                Icon(Icons.AutoMirrored.Filled.OpenInNew, null, modifier = Modifier.size(16.dp))
                                Spacer(Modifier.width(6.dp))
                                Text("Ansehen")
                            }
                            OutlinedButton(onClick = { onShareFile(result.file, result.format.mimeType) }, modifier = Modifier.weight(1f)) {
                                Icon(Icons.Default.Share, null, modifier = Modifier.size(16.dp))
                                Spacer(Modifier.width(6.dp))
                                Text("Teilen")
                            }
                        }
                    }
                }
            }
            Spacer(Modifier.height(24.dp))
        }
    }
}
