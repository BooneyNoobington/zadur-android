package de.zadur.android.ui.sheets

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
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
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Flag
import androidx.compose.material.icons.filled.Restore
import androidx.compose.material.icons.filled.Schedule
import androidx.compose.material.icons.filled.Verified
import androidx.compose.material.icons.filled.Warning
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Tab
import androidx.compose.material3.TabRow
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp
import de.zadur.android.ui.BookVersionEntry
import de.zadur.android.ui.OpenMergeState
import de.zadur.android.ui.ZadurViewModel
import de.zadur.android.ui.theme.ZadurColors
import de.zadur.core.crypto.BookStamps
import de.zadur.core.crypto.SignatureInfo
import de.zadur.core.git.SceneVersion
import de.zadur.core.model.ConflictResolution
import de.zadur.core.model.ConflictSegment
import de.zadur.core.model.MergeConflict
import de.zadur.core.model.MergeDecisions
import de.zadur.core.model.WordDiff
import kotlinx.coroutines.launch
import java.io.File
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale

private val dateTimeFmt = DateTimeFormatter.ofPattern("dd.MM.yyyy, HH:mm", Locale.GERMAN)
    .withZone(ZoneId.systemDefault())

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun VerlaufSheet(
    vm: ZadurViewModel,
    isDark: Boolean,
    onDismiss: () -> Unit,
    onShareProofFile: (File) -> Unit
) {
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    val scope = rememberCoroutineScope()
    var tab by remember { mutableIntStateOf(if (vm.selectedSceneId != null) 0 else 1) }
    var inspectingVersion by remember { mutableStateOf<SceneVersion?>(null) }
    var inspectingBookEntry by remember { mutableStateOf<BookVersionEntry?>(null) }

    ModalBottomSheet(onDismissRequest = onDismiss, sheetState = sheetState) {
        Column(modifier = Modifier.fillMaxWidth().height(580.dp)) {
            Text(
                "Verlauf",
                style = MaterialTheme.typography.headlineSmall,
                fontWeight = FontWeight.SemiBold,
                modifier = Modifier.padding(horizontal = 20.dp, vertical = 6.dp)
            )
            when {
                inspectingVersion != null -> {
                    SceneVersionDiffView(
                        vm = vm,
                        version = inspectingVersion!!,
                        isDark = isDark,
                        onBack = { inspectingVersion = null }
                    )
                }
                inspectingBookEntry != null -> {
                    BookVersionDetailView(
                        vm = vm,
                        entry = inspectingBookEntry!!,
                        onBack = { inspectingBookEntry = null },
                        onExportProof = { hash ->
                            scope.launch {
                                val zip = vm.buildVersionProofZip(hash)
                                if (zip != null) onShareProofFile(zip)
                            }
                        }
                    )
                }
                else -> {
                    TabRow(selectedTabIndex = tab) {
                        Tab(selected = tab == 0, onClick = { tab = 0 }, text = { Text("Diese Szene") })
                        Tab(selected = tab == 1, onClick = { tab = 1 }, text = { Text("Versionen des Buchs") })
                    }
                    if (tab == 0) {
                        if (vm.sceneHistory.isEmpty()) {
                            Text(
                                "Noch keine gespeicherten Fassungen dieser Szene.",
                                style = MaterialTheme.typography.bodyMedium,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier.padding(20.dp)
                            )
                        } else {
                            LazyColumn(modifier = Modifier.fillMaxSize()) {
                                items(vm.sceneHistory, key = { it.id }) { sv ->
                                    Column(
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .clickable { inspectingVersion = sv }
                                            .padding(horizontal = 20.dp, vertical = 12.dp)
                                    ) {
                                        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                            Text(
                                                if (sv.isSnapshot) "Schnappschuss" else sv.commit.subject,
                                                style = MaterialTheme.typography.bodyMedium,
                                                fontWeight = FontWeight.Medium,
                                                modifier = Modifier.weight(1f)
                                            )
                                            Text(
                                                dateTimeFmt.format(sv.commit.date),
                                                style = MaterialTheme.typography.labelSmall,
                                                color = MaterialTheme.colorScheme.onSurfaceVariant
                                            )
                                        }
                                        if (!sv.isSnapshot) {
                                            Text(
                                                "${sv.commit.author} · ${sv.commit.shortHash}",
                                                style = MaterialTheme.typography.labelSmall,
                                                color = MaterialTheme.colorScheme.onSurfaceVariant
                                            )
                                        }
                                    }
                                    HorizontalDivider()
                                }
                            }
                        }
                    } else {
                        LazyColumn(modifier = Modifier.fillMaxSize()) {
                            items(vm.bookVersionEntries, key = { it.commit.hash }) { entry ->
                                Column(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .clickable { inspectingBookEntry = entry }
                                        .padding(horizontal = 20.dp, vertical = 12.dp),
                                    verticalArrangement = Arrangement.spacedBy(4.dp)
                                ) {
                                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                        if (entry.milestones.isNotEmpty()) {
                                            Icon(Icons.Default.Flag, null, modifier = Modifier.size(16.dp), tint = MaterialTheme.colorScheme.primary)
                                        }
                                        Text(
                                            entry.commit.subject,
                                            style = MaterialTheme.typography.bodyMedium,
                                            fontWeight = FontWeight.Medium,
                                            modifier = Modifier.weight(1f)
                                        )
                                        if (entry.signature.isSigned) {
                                            Icon(
                                                if (entry.signature.state == SignatureInfo.State.BAD) Icons.Default.Warning else Icons.Default.Verified,
                                                contentDescription = "Signiert",
                                                modifier = Modifier.size(16.dp),
                                                tint = if (entry.signature.state == SignatureInfo.State.GOOD) ZadurColors.StatusDone else MaterialTheme.colorScheme.onSurfaceVariant
                                            )
                                        }
                                        if (entry.stamps.isNotEmpty()) {
                                            Icon(Icons.Default.Schedule, contentDescription = "Zeitstempel", modifier = Modifier.size(16.dp), tint = MaterialTheme.colorScheme.primary)
                                        }
                                    }
                                    if (entry.milestones.isNotEmpty()) {
                                        Text(
                                            entry.milestones.joinToString(" · ") { it.name },
                                            style = MaterialTheme.typography.labelMedium,
                                            color = MaterialTheme.colorScheme.primary
                                        )
                                    }
                                    Text(
                                        "${dateTimeFmt.format(entry.commit.date)} · ${entry.commit.author} · ${entry.commit.shortHash}",
                                        style = MaterialTheme.typography.labelSmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant
                                    )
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

@Composable
private fun SceneVersionDiffView(
    vm: ZadurViewModel,
    version: SceneVersion,
    isDark: Boolean,
    onBack: () -> Unit
) {
    var segments by remember(version.id) { mutableStateOf<List<WordDiff.Segment>>(emptyList()) }
    var summary by remember(version.id) { mutableStateOf(WordDiff.Summary()) }

    LaunchedEffect(version.id) {
        val older = vm.loadVersionText(version)
        val now = vm.currentOpenSceneText()
        val diff = WordDiff.diff(older, now)
        segments = diff
        summary = WordDiff.summary(diff)
    }

    Column(modifier = Modifier.fillMaxSize().padding(horizontal = 20.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.SpaceBetween, modifier = Modifier.fillMaxWidth()) {
            TextButton(onClick = onBack) { Text("← Zurück") }
            Text(
                "+${summary.insertedWords} / -${summary.removedWords} Wörter seitdem",
                style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
        Text(
            "${if (version.isSnapshot) "Schnappschuss" else version.commit.subject} · ${dateTimeFmt.format(version.commit.date)}",
            style = MaterialTheme.typography.titleSmall,
            modifier = Modifier.padding(bottom = 8.dp)
        )
        Box(
            modifier = Modifier
                .weight(1f)
                .fillMaxWidth()
                .clip(RoundedCornerShape(10.dp))
                .background(MaterialTheme.colorScheme.surfaceVariant)
                .verticalScroll(rememberScrollState())
                .padding(14.dp)
        ) {
            WordDiffText(segments = segments, isDark = isDark)
        }
        Spacer(Modifier.height(10.dp))
        Button(
            onClick = { vm.restoreSceneVersion(version) },
            modifier = Modifier.fillMaxWidth().padding(bottom = 16.dp)
        ) {
            Icon(Icons.Default.Restore, null, modifier = Modifier.size(18.dp))
            Spacer(Modifier.width(8.dp))
            Text("Diese Fassung wiederherstellen")
        }
    }
}

@Composable
fun WordDiffText(segments: List<WordDiff.Segment>, isDark: Boolean) {
    val insBg = if (isDark) ZadurColors.DiffInsertedBgDark else ZadurColors.DiffInsertedBgLight
    val insFg = if (isDark) ZadurColors.DiffInsertedTextDark else ZadurColors.DiffInsertedTextLight
    val remBg = if (isDark) ZadurColors.DiffRemovedBgDark else ZadurColors.DiffRemovedBgLight
    val remFg = if (isDark) ZadurColors.DiffRemovedTextDark else ZadurColors.DiffRemovedTextLight

    val annotated = remember(segments, isDark) {
        buildAnnotatedString {
            for (seg in segments) {
                when (seg.kind) {
                    WordDiff.Kind.SAME -> append(seg.text)
                    WordDiff.Kind.INSERTED -> withStyle(SpanStyle(background = insBg, color = insFg)) { append(seg.text) }
                    WordDiff.Kind.REMOVED -> withStyle(
                        SpanStyle(background = remBg, color = remFg, textDecoration = TextDecoration.LineThrough)
                    ) { append(seg.text) }
                }
            }
        }
    }
    Text(annotated, fontFamily = FontFamily.Serif, style = MaterialTheme.typography.bodyMedium)
}

@Composable
private fun BookVersionDetailView(
    vm: ZadurViewModel,
    entry: BookVersionEntry,
    onBack: () -> Unit,
    onExportProof: (String) -> Unit
) {
    val labels = remember(vm.bookSignersList) { vm.bookSignersList.associate { it.fingerprint to it.label } }
    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 20.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        TextButton(onClick = onBack) { Text("← Alle Versionen") }
        Text(entry.commit.subject, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
        Text(
            "${dateTimeFmt.format(entry.commit.date)} · ${entry.commit.author}\nCommit: ${entry.commit.hash}",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
        HorizontalDivider()
        Text("Signatur", style = MaterialTheme.typography.titleSmall, color = MaterialTheme.colorScheme.primary)
        Text(entry.signature.text(labels), style = MaterialTheme.typography.bodyMedium)

        HorizontalDivider()
        Text("Zeitstempel", style = MaterialTheme.typography.titleSmall, color = MaterialTheme.colorScheme.primary)
        if (entry.stamps.isEmpty()) {
            Text("Für diese Version liegt kein Zeitstempel vor.", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        } else {
            Text(BookStamps.formatRecords(entry.stamps), style = MaterialTheme.typography.bodySmall)
        }

        Spacer(Modifier.height(8.dp))
        Button(onClick = { onExportProof(entry.commit.hash) }, modifier = Modifier.fillMaxWidth()) {
            Text("Nachweis-Paket (.zip) speichern / teilen …")
        }
        Spacer(Modifier.height(16.dp))
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun MergeResolutionScreen(
    state: OpenMergeState,
    vm: ZadurViewModel,
    isDark: Boolean,
    onCancel: () -> Unit
) {
    var decisions by remember(state) { mutableStateOf(state.decisions) }
    val allResolved = state.merge.conflicts.all { decisions.isResolved(it) }
    val scope = rememberCoroutineScope()

    Scaffold(
        topBar = {
            TopAppBar(
                navigationIcon = {
                    IconButton(onClick = onCancel) { Icon(Icons.Default.Close, contentDescription = "Abbrechen") }
                },
                title = { Text(state.title) },
                actions = {
                    Button(
                        enabled = allResolved && !vm.busy,
                        onClick = { scope.launch { state.onApply(decisions) } },
                        modifier = Modifier.padding(end = 8.dp)
                    ) { Text("Übernehmen") }
                }
            )
        }
    ) { padding ->
        LazyColumn(
            modifier = Modifier
                .fillMaxSize()
                .padding(padding)
                .padding(horizontal = 16.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp)
        ) {
            item {
                Text(
                    "Beide Seiten haben dieselben Stellen verändert. Wähle für jede Stelle, welche Fassung gelten soll.",
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(top = 8.dp)
                )
            }

            items(state.merge.conflicts, key = { it.path }) { conflict ->
                val title = conflict.sceneId?.let { vm.sceneTitleById(it) } ?: conflict.path
                Card(
                    colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerLow),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                        Text(title, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
                        when (val kind = conflict.kind) {
                            is MergeConflict.Kind.Text -> {
                                kind.segments.forEachIndexed { segIdx, seg ->
                                    if (seg is ConflictSegment.Conflict) {
                                        val choice = decisions.passages[conflict.path]?.get(segIdx)
                                        var customMode by remember(conflict.path, segIdx) { mutableStateOf(choice is MergeDecisions.Choice.Custom) }
                                        var customText by remember(conflict.path, segIdx) {
                                            mutableStateOf((choice as? MergeDecisions.Choice.Custom)?.text ?: seg.main)
                                        }
                                        val diff = remember(seg) { WordDiff.diff(seg.main, seg.experiment) }

                                        Text("Unterschiede:", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                                        WordDiffText(segments = diff, isDark = isDark)

                                        Column(
                                            modifier = Modifier
                                                .fillMaxWidth()
                                                .clip(RoundedCornerShape(8.dp))
                                                .background(MaterialTheme.colorScheme.surface)
                                                .padding(10.dp)
                                        ) {
                                            Text(state.oursLabel, style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.primary)
                                            Text(seg.main.trim(), fontFamily = FontFamily.Serif, style = MaterialTheme.typography.bodySmall)
                                        }
                                        Column(
                                            modifier = Modifier
                                                .fillMaxWidth()
                                                .clip(RoundedCornerShape(8.dp))
                                                .background(MaterialTheme.colorScheme.surface)
                                                .padding(10.dp)
                                        ) {
                                            Text(state.theirsLabel, style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.tertiary)
                                            Text(seg.experiment.trim(), fontFamily = FontFamily.Serif, style = MaterialTheme.typography.bodySmall)
                                        }

                                        Row(horizontalArrangement = Arrangement.spacedBy(6.dp), modifier = Modifier.fillMaxWidth()) {
                                            ChoiceChipButton(
                                                label = state.oursLabel,
                                                selected = choice == MergeDecisions.Choice.Main,
                                                onClick = {
                                                    customMode = false
                                                    decisions = decisions.choosePassage(conflict.path, segIdx, MergeDecisions.Choice.Main)
                                                },
                                                modifier = Modifier.weight(1f)
                                            )
                                            ChoiceChipButton(
                                                label = state.theirsLabel,
                                                selected = choice == MergeDecisions.Choice.Experiment,
                                                onClick = {
                                                    customMode = false
                                                    decisions = decisions.choosePassage(conflict.path, segIdx, MergeDecisions.Choice.Experiment)
                                                },
                                                modifier = Modifier.weight(1f)
                                            )
                                        }
                                        Row(horizontalArrangement = Arrangement.spacedBy(6.dp), modifier = Modifier.fillMaxWidth()) {
                                            ChoiceChipButton(
                                                label = "Beide behalten",
                                                selected = choice == MergeDecisions.Choice.Both,
                                                onClick = {
                                                    customMode = false
                                                    decisions = decisions.choosePassage(conflict.path, segIdx, MergeDecisions.Choice.Both)
                                                },
                                                modifier = Modifier.weight(1f)
                                            )
                                            ChoiceChipButton(
                                                label = "Selbst formulieren",
                                                selected = customMode || choice is MergeDecisions.Choice.Custom,
                                                onClick = {
                                                    customMode = true
                                                    decisions = decisions.choosePassage(conflict.path, segIdx, MergeDecisions.Choice.Custom(customText))
                                                },
                                                modifier = Modifier.weight(1f)
                                            )
                                        }
                                        if (customMode) {
                                            OutlinedTextField(
                                                value = customText,
                                                onValueChange = {
                                                    customText = it
                                                    decisions = decisions.choosePassage(conflict.path, segIdx, MergeDecisions.Choice.Custom(it))
                                                },
                                                label = { Text("Eigener Text") },
                                                minLines = 3,
                                                modifier = Modifier.fillMaxWidth()
                                            )
                                        }
                                        HorizontalDivider()
                                    }
                                }
                            }
                            MergeConflict.Kind.DeletedInMain, MergeConflict.Kind.DeletedInExperiment -> {
                                val chosen = decisions.wholeFile[conflict.path]
                                Text(
                                    if (kind == MergeConflict.Kind.DeletedInMain) {
                                        "In „${state.oursLabel}“ gelöscht, in „${state.theirsLabel}“ weiterbearbeitet."
                                    } else {
                                        "In „${state.theirsLabel}“ gelöscht, in „${state.oursLabel}“ weiterbearbeitet."
                                    },
                                    style = MaterialTheme.typography.bodySmall
                                )
                                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                    ChoiceChipButton(
                                        label = "Szene behalten",
                                        selected = chosen == ConflictResolution.Keep,
                                        onClick = { decisions = decisions.chooseWholeFile(conflict.path, ConflictResolution.Keep) },
                                        modifier = Modifier.weight(1f)
                                    )
                                    ChoiceChipButton(
                                        label = "Szene löschen",
                                        selected = chosen == ConflictResolution.Delete,
                                        onClick = { decisions = decisions.chooseWholeFile(conflict.path, ConflictResolution.Delete) },
                                        modifier = Modifier.weight(1f)
                                    )
                                }
                            }
                            MergeConflict.Kind.Whole -> {
                                val chosen = decisions.wholeFile[conflict.path]
                                Text("Beide Seiten haben diese Datei geändert.", style = MaterialTheme.typography.bodySmall)
                                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                    ChoiceChipButton(
                                        label = state.oursLabel,
                                        selected = chosen == ConflictResolution.Main,
                                        onClick = { decisions = decisions.chooseWholeFile(conflict.path, ConflictResolution.Main) },
                                        modifier = Modifier.weight(1f)
                                    )
                                    ChoiceChipButton(
                                        label = state.theirsLabel,
                                        selected = chosen == ConflictResolution.Experiment,
                                        onClick = { decisions = decisions.chooseWholeFile(conflict.path, ConflictResolution.Experiment) },
                                        modifier = Modifier.weight(1f)
                                    )
                                }
                            }
                        }
                    }
                }
            }
            item { Spacer(Modifier.height(24.dp)) }
        }
    }
}

@Composable
private fun ChoiceChipButton(
    label: String,
    selected: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier
) {
    if (selected) {
        Button(onClick = onClick, modifier = modifier) { Text(label, maxLines = 1) }
    } else {
        OutlinedButton(onClick = onClick, modifier = modifier) { Text(label, maxLines = 1) }
    }
}
