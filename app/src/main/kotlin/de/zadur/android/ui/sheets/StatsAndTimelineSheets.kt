package de.zadur.android.ui.sheets

import androidx.compose.foundation.Canvas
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
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.SegmentedButton
import androidx.compose.material3.SegmentedButtonDefaults
import androidx.compose.material3.SingleChoiceSegmentedButtonRow
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import de.zadur.android.ui.ActiveSheet
import de.zadur.android.ui.ZadurViewModel
import de.zadur.android.ui.theme.ZadurColors
import java.text.NumberFormat
import java.time.DayOfWeek
import java.time.LocalDate
import java.time.temporal.TemporalAdjusters
import java.util.Locale

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun StatsSheet(vm: ZadurViewModel, onDismiss: () -> Unit) {
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    val nf = remember { NumberFormat.getIntegerInstance(Locale.GERMAN) }
    val stats = vm.writingStats
    val today = LocalDate.now()
    val weekStart = today.with(TemporalAdjusters.previousOrSame(DayOfWeek.MONDAY))
    val weekTotal = stats.total(weekStart, today.plusDays(1))
    val todayWords = stats.wordsToday(vm.bookVersionEntries.firstOrNull()?.commit, vm.totalWords, today)
    val streak = stats.streak(today)

    var dailyGoalText by remember(vm.dailyWordGoal) { mutableStateOf(if (vm.dailyWordGoal > 0) vm.dailyWordGoal.toString() else "") }
    var bookGoalText by remember(vm.manifest?.wordGoal) { mutableStateOf(vm.manifest?.wordGoal?.toString().orEmpty()) }

    ModalBottomSheet(onDismissRequest = onDismiss, sheetState = sheetState) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 20.dp, vertical = 6.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp)
        ) {
            Text("Schreibstatistik", style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.SemiBold)

            // 2x2 KPI tiles
            Row(horizontalArrangement = Arrangement.spacedBy(10.dp), modifier = Modifier.fillMaxWidth()) {
                StatTile("Heute", "${nf.format(todayWords)} Wörter", Modifier.weight(1f))
                StatTile("Diese Woche", "${nf.format(weekTotal.words)} Wörter", Modifier.weight(1f))
            }
            Row(horizontalArrangement = Arrangement.spacedBy(10.dp), modifier = Modifier.fillMaxWidth()) {
                StatTile("Serie", if (streak == 1) "1 Tag" else "$streak Tage", Modifier.weight(1f))
                StatTile("Buch gesamt", "${nf.format(vm.totalWords)} Wörter", Modifier.weight(1f))
            }

            // Goals
            Text("Ziele", style = MaterialTheme.typography.titleSmall, color = MaterialTheme.colorScheme.primary)
            if (vm.dailyWordGoal > 0) {
                val progress = (todayWords.toFloat() / vm.dailyWordGoal.toFloat()).coerceIn(0f, 1f)
                Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    Text("Tagesziel: ${nf.format(todayWords.coerceAtLeast(0))} / ${nf.format(vm.dailyWordGoal)} Wörter", style = MaterialTheme.typography.bodySmall)
                    LinearProgressIndicator(progress = { progress }, modifier = Modifier.fillMaxWidth().height(8.dp).clip(RoundedCornerShape(4.dp)))
                }
            }
            vm.manifest?.wordGoal?.let { bg ->
                val progress = (vm.totalWords.toFloat() / bg.toFloat()).coerceIn(0f, 1f)
                Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    Text("Buchziel: ${nf.format(vm.totalWords)} / ${nf.format(bg)} Wörter (${(progress * 100).toInt()} %)", style = MaterialTheme.typography.bodySmall)
                    LinearProgressIndicator(progress = { progress }, modifier = Modifier.fillMaxWidth().height(8.dp).clip(RoundedCornerShape(4.dp)))
                }
            }

            Row(horizontalArrangement = Arrangement.spacedBy(10.dp), modifier = Modifier.fillMaxWidth()) {
                OutlinedTextField(
                    value = dailyGoalText,
                    onValueChange = { s ->
                        dailyGoalText = s.filter { it.isDigit() }
                        vm.updateDailyWordGoal(dailyGoalText.toIntOrNull() ?: 0)
                    },
                    label = { Text("Tagesziel") },
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                    singleLine = true,
                    modifier = Modifier.weight(1f)
                )
                OutlinedTextField(
                    value = bookGoalText,
                    onValueChange = { s ->
                        bookGoalText = s.filter { it.isDigit() }
                        vm.setBookWordGoal(bookGoalText.toIntOrNull())
                    },
                    label = { Text("Buchziel") },
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                    singleLine = true,
                    modifier = Modifier.weight(1f)
                )
            }

            // Daily bars (last 14 days)
            val recentDays = (13 downTo 0).map { offset ->
                val d = today.minusDays(offset.toLong())
                d to (stats.day(d)?.words ?: 0).coerceAtLeast(0)
            }
            if (recentDays.any { it.second > 0 }) {
                Text("Letzte 14 Tage", style = MaterialTheme.typography.titleSmall, color = MaterialTheme.colorScheme.primary)
                val barColor = MaterialTheme.colorScheme.primary
                val bgColor = MaterialTheme.colorScheme.surfaceVariant
                val maxVal = recentDays.maxOf { it.second }.coerceAtLeast(1)
                Canvas(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(110.dp)
                        .clip(RoundedCornerShape(10.dp))
                        .background(bgColor)
                        .padding(12.dp)
                ) {
                    val slotW = size.width / recentDays.size
                    val barW = slotW * 0.62f
                    recentDays.forEachIndexed { i, (_, words) ->
                        val h = (words.toFloat() / maxVal.toFloat()) * size.height
                        if (h > 1f) {
                            drawRoundRect(
                                color = barColor,
                                topLeft = Offset(i * slotW + (slotW - barW) / 2f, size.height - h),
                                size = Size(barW, h),
                                cornerRadius = CornerRadius(4.dp.toPx(), 4.dp.toPx())
                            )
                        }
                    }
                }
            }

            // Growth line chart
            if (stats.progress.size >= 2) {
                Text("Wachstum des Buchs", style = MaterialTheme.typography.titleSmall, color = MaterialTheme.colorScheme.primary)
                val lineColor = MaterialTheme.colorScheme.primary
                val bgColor = MaterialTheme.colorScheme.surfaceVariant
                val maxW = stats.progress.maxOf { it.words }.coerceAtLeast(1)
                Canvas(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(110.dp)
                        .clip(RoundedCornerShape(10.dp))
                        .background(bgColor)
                        .padding(12.dp)
                ) {
                    val path = Path()
                    stats.progress.forEachIndexed { idx, pt ->
                        val x = idx.toFloat() / (stats.progress.size - 1).coerceAtLeast(1) * size.width
                        val y = size.height - (pt.words.toFloat() / maxW.toFloat()) * size.height
                        if (idx == 0) path.moveTo(x, y) else path.lineTo(x, y)
                    }
                    drawPath(path, color = lineColor, style = Stroke(width = 2.5.dp.toPx(), cap = StrokeCap.Round))
                }
            }

            // Chapter breakdown
            if (vm.contents.chapters.isNotEmpty()) {
                Text("Kapitel", style = MaterialTheme.typography.titleSmall, color = MaterialTheme.colorScheme.primary)
                val maxCh = vm.contents.chapters.maxOf { ch -> ch.scenes.sumOf { it.words } }.coerceAtLeast(1)
                vm.contents.chapters.forEach { ch ->
                    val chWords = ch.scenes.sumOf { it.words }
                    Column(verticalArrangement = Arrangement.spacedBy(3.dp)) {
                        Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                            Text(ch.title, style = MaterialTheme.typography.bodySmall)
                            Text("${nf.format(chWords)} Wörter", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                        LinearProgressIndicator(
                            progress = { (chWords.toFloat() / maxCh.toFloat()).coerceIn(0f, 1f) },
                            modifier = Modifier.fillMaxWidth().height(6.dp).clip(RoundedCornerShape(3.dp))
                        )
                    }
                }
            }
            Spacer(Modifier.height(24.dp))
        }
    }
}

@Composable
private fun StatTile(label: String, value: String, modifier: Modifier = Modifier) {
    Card(
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerLow),
        modifier = modifier
    ) {
        Column(modifier = Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Text(label, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            Text(value, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun TimelineSheet(vm: ZadurViewModel, onDismiss: () -> Unit) {
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    var orderMode by remember { mutableIntStateOf(0) } // 0 = Reading order, 1 = Chronological

    val displayed = remember(vm.timelineEntries, orderMode) {
        if (orderMode == 0) vm.timelineEntries
        else vm.timelineEntries.sortedWith(compareBy(nullsLast()) { it.time })
    }

    ModalBottomSheet(onDismissRequest = onDismiss, sheetState = sheetState) {
        Column(modifier = Modifier.fillMaxWidth().height(580.dp)) {
            Text(
                "Zeitleiste",
                style = MaterialTheme.typography.headlineSmall,
                fontWeight = FontWeight.SemiBold,
                modifier = Modifier.padding(horizontal = 20.dp, vertical = 4.dp)
            )
            SingleChoiceSegmentedButtonRow(
                modifier = Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 8.dp)
            ) {
                listOf("Lesereihenfolge", "Zeitlich").forEachIndexed { idx, label ->
                    SegmentedButton(
                        selected = orderMode == idx,
                        onClick = { orderMode = idx },
                        shape = SegmentedButtonDefaults.itemShape(idx, 2)
                    ) { Text(label) }
                }
            }

            if (displayed.isEmpty()) {
                Text(
                    "Noch keine Szenen vorhanden.",
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(20.dp)
                )
            } else {
                LazyColumn(modifier = Modifier.fillMaxSize()) {
                    items(displayed, key = { it.sceneId }) { entry ->
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clickable {
                                    vm.activeSheet = ActiveSheet.NONE
                                    vm.selectScene(entry.sceneId)
                                }
                                .padding(horizontal = 20.dp, vertical = 12.dp),
                            verticalAlignment = Alignment.Top,
                            horizontalArrangement = Arrangement.spacedBy(12.dp)
                        ) {
                            Text(
                                "#${entry.position}",
                                style = MaterialTheme.typography.labelMedium,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier.width(28.dp)
                            )
                            Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                    Text(entry.title, style = MaterialTheme.typography.bodyLarge, fontWeight = FontWeight.Medium)
                                    if (entry.isFlashback) {
                                        Surface(
                                            shape = RoundedCornerShape(6.dp),
                                            color = ZadurColors.StatusDraft.copy(alpha = 0.2f)
                                        ) {
                                            Text(
                                                "Rückblende",
                                                style = MaterialTheme.typography.labelSmall,
                                                color = ZadurColors.StatusDraft,
                                                fontWeight = FontWeight.SemiBold,
                                                modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp)
                                            )
                                        }
                                    }
                                }
                                val meta = listOfNotNull(
                                    entry.timeText.takeIf { it.isNotEmpty() } ?: "Ohne Datum",
                                    entry.place,
                                    entry.chapterTitle.takeIf { it.isNotEmpty() }
                                ).joinToString(" · ")
                                Text(meta, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                            }
                        }
                        HorizontalDivider()
                    }
                }
            }
        }
    }
}
