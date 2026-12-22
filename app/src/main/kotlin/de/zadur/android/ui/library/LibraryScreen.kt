package de.zadur.android.ui.library

import android.graphics.BitmapFactory
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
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
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.ArrowDownward
import androidx.compose.material.icons.filled.AutoStories
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Image
import androidx.compose.material.icons.filled.Restore
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material.icons.filled.VerifiedUser
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SegmentedButton
import androidx.compose.material3.SegmentedButtonDefaults
import androidx.compose.material3.SingleChoiceSegmentedButtonRow
import androidx.compose.material3.Slider
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import de.zadur.android.platform.ThemeMode
import de.zadur.android.ui.ActiveSheet
import de.zadur.android.ui.ServerTask
import de.zadur.android.ui.ZadurViewModel
import de.zadur.android.ui.theme.ZadurColors
import de.zadur.core.crypto.ServerCertificates
import de.zadur.core.git.HttpLogin
import de.zadur.core.git.LocalBookSummary
import java.io.File
import kotlin.math.roundToInt

private sealed interface ShelfItem {
    data class Book(val summary: LocalBookSummary) : ShelfItem
    data object NewBook : ShelfItem
    data object LoadServer : ShelfItem
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun LibraryScreen(
    vm: ZadurViewModel,
    onPickCoverForBook: (File) -> Unit,
    onPickBackupToRestore: () -> Unit,
    onPickBackupFolder: () -> Unit
) {
    var deletingBook by remember { mutableStateOf<LocalBookSummary?>(null) }

    Scaffold(
        topBar = {
            TopAppBar(
                title = {
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Text("Bücher", fontWeight = FontWeight.SemiBold)
                    }
                },
                colors = TopAppBarDefaults.topAppBarColors(containerColor = MaterialTheme.colorScheme.background),
                actions = {
                    IconButton(onClick = { vm.activeSheet = ActiveSheet.SETTINGS }) {
                        Icon(Icons.Default.Settings, contentDescription = "Einstellungen")
                    }
                }
            )
        }
    ) { padding ->
        BoxWithConstraints(
            modifier = Modifier
                .fillMaxSize()
                .padding(padding)
                .background(MaterialTheme.colorScheme.background)
        ) {
            val isWide = maxWidth >= 600.dp
            val hPad = if (isWide) 32.dp else 20.dp
            val spacing = if (isWide) 28.dp else 18.dp
            val minCover = if (isWide) 146.dp else 102.dp
            val maxCover = if (isWide) 186.dp else 148.dp
            val avail = (maxWidth - hPad * 2 - 8.dp).coerceAtLeast(minCover)
            val columns = maxOf(2, ((avail + spacing) / (minCover + spacing)).toInt())
            val coverWidth = minOf(maxCover, (avail - spacing * (columns - 1)) / columns)

            val items: List<ShelfItem> = vm.localBooks.map { ShelfItem.Book(it) } + ShelfItem.NewBook + ShelfItem.LoadServer
            val rows = items.chunked(columns)

            LazyColumn(
                modifier = Modifier.fillMaxSize(),
                contentPadding = PaddingValues(horizontal = hPad, vertical = 14.dp),
                verticalArrangement = Arrangement.spacedBy(if (isWide) 28.dp else 22.dp)
            ) {
                if (vm.localBooks.isEmpty()) {
                    item {
                        Text(
                            text = "Ein Buch hat seine ganze Geschichte in sich: Jede Version, die du sicherst, bleibt erhalten, auch ohne Server. Einen Server kannst du jederzeit später verbinden.",
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }

                items(rows.size) { rowIndex ->
                    val row = rows[rowIndex]
                    ShelfRow(
                        items = row,
                        coverWidth = coverWidth,
                        spacing = spacing,
                        vm = vm,
                        isWide = isWide,
                        onPickCover = onPickCoverForBook,
                        onAskDelete = { deletingBook = it }
                    )
                }

                item {
                    if (vm.busy || vm.statusMessage.isNotEmpty()) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(10.dp),
                            modifier = Modifier.padding(top = 6.dp)
                        ) {
                            if (vm.busy) CircularProgressIndicator(modifier = Modifier.size(18.dp), strokeWidth = 2.dp)
                            Text(
                                vm.statusMessage.ifEmpty { "Einen Moment …" },
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                    } else if (vm.localBooks.isNotEmpty()) {
                        Text(
                            "Ein Buch lange drücken: Titelbild wählen oder Buch löschen.",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.72f)
                        )
                    }
                }
            }
        }
    }

    if (vm.activeSheet == ActiveSheet.NEW_BOOK) {
        NewBookDialog(vm = vm, onDismiss = { vm.activeSheet = ActiveSheet.NONE })
    }
    if (vm.activeSheet == ActiveSheet.SETTINGS) {
        SettingsSheet(
            vm = vm,
            onDismiss = { vm.activeSheet = ActiveSheet.NONE },
            onPickBackupToRestore = onPickBackupToRestore,
            onPickBackupFolder = onPickBackupFolder
        )
    }
    vm.serverTask?.let { task ->
        ServerSheetDialog(vm = vm, task = task, onDismiss = { vm.serverTask = null })
    }
    deletingBook?.let { target ->
        AlertDialog(
            onDismissRequest = { deletingBook = null },
            title = { Text("Buch von diesem Gerät löschen?") },
            text = {
                Text(
                    if (target.hasServer) {
                        "„${target.title}“ wird von diesem Gerät entfernt. Auf dem Server bleibt es erhalten."
                    } else {
                        "„${target.title}“ liegt nur auf diesem Gerät und wird mit seiner gesamten Geschichte dauerhaft gelöscht."
                    }
                )
            },
            confirmButton = {
                Button(
                    onClick = {
                        deletingBook = null
                        vm.deleteLocalBook(target.dir)
                    },
                    colors = ButtonDefaults.buttonColors(containerColor = MaterialTheme.colorScheme.error)
                ) { Text("Löschen") }
            },
            dismissButton = {
                TextButton(onClick = { deletingBook = null }) { Text("Abbrechen") }
            }
        )
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun ShelfRow(
    items: List<ShelfItem>,
    coverWidth: Dp,
    spacing: Dp,
    vm: ZadurViewModel,
    isWide: Boolean,
    onPickCover: (File) -> Unit,
    onAskDelete: (LocalBookSummary) -> Unit
) {
    Column(modifier = Modifier.fillMaxWidth()) {
        Row(
            modifier = Modifier.padding(horizontal = 4.dp),
            horizontalArrangement = Arrangement.spacedBy(spacing),
            verticalAlignment = Alignment.Bottom
        ) {
            for (item in items) {
                when (item) {
                    is ShelfItem.Book -> {
                        var menuOpen by remember { mutableStateOf(false) }
                        Box(modifier = Modifier.width(coverWidth)) {
                            BookCoverView(
                                book = item.summary,
                                width = coverWidth,
                                modifier = Modifier.combinedClickable(
                                    enabled = !vm.busy,
                                    onClick = { vm.openBook(item.summary.dir, openFirstScene = isWide) },
                                    onLongClick = { menuOpen = true }
                                )
                            )
                            DropdownMenu(expanded = menuOpen, onDismissRequest = { menuOpen = false }) {
                                DropdownMenuItem(
                                    text = { Text("Öffnen") },
                                    leadingIcon = { Icon(Icons.Default.AutoStories, null) },
                                    onClick = {
                                        menuOpen = false
                                        vm.openBook(item.summary.dir, openFirstScene = isWide)
                                    }
                                )
                                DropdownMenuItem(
                                    text = { Text("Titelbild wählen …") },
                                    leadingIcon = { Icon(Icons.Default.Image, null) },
                                    onClick = {
                                        menuOpen = false
                                        onPickCover(item.summary.dir)
                                    }
                                )
                                if (item.summary.coverFile != null) {
                                    DropdownMenuItem(
                                        text = { Text("Titelbild entfernen") },
                                        onClick = {
                                            menuOpen = false
                                            vm.removeBookCover(item.summary.dir)
                                        }
                                    )
                                }
                                HorizontalDivider()
                                DropdownMenuItem(
                                    text = { Text("Löschen …", color = MaterialTheme.colorScheme.error) },
                                    leadingIcon = { Icon(Icons.Default.Delete, null, tint = MaterialTheme.colorScheme.error) },
                                    onClick = {
                                        menuOpen = false
                                        onAskDelete(item.summary)
                                    }
                                )
                            }
                        }
                    }
                    ShelfItem.NewBook -> {
                        EmptyShelfPlace(
                            icon = Icons.Default.Add,
                            contentDescription = "Neues Buch",
                            width = coverWidth,
                            enabled = !vm.busy,
                            onClick = { vm.activeSheet = ActiveSheet.NEW_BOOK }
                        )
                    }
                    ShelfItem.LoadServer -> {
                        EmptyShelfPlace(
                            icon = Icons.Default.ArrowDownward,
                            contentDescription = "Buch vom Server laden",
                            width = coverWidth,
                            enabled = !vm.busy,
                            onClick = { vm.openServerSheet(ServerTask.LOAD) }
                        )
                    }
                }
            }
        }

        // Shelf board hairline + soft drop shadow
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .height(1.dp)
                .background(MaterialTheme.colorScheme.onSurface.copy(alpha = 0.16f))
        )
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .height(7.dp)
                .background(
                    Brush.verticalGradient(
                        listOf(MaterialTheme.colorScheme.onSurface.copy(alpha = 0.08f), Color.Transparent)
                    )
                )
        )

        // Captions below shelf board
        Row(
            modifier = Modifier.padding(horizontal = 4.dp, vertical = 2.dp),
            horizontalArrangement = Arrangement.spacedBy(spacing),
            verticalAlignment = Alignment.Top
        ) {
            for (item in items) {
                Box(modifier = Modifier.width(coverWidth)) {
                    when (item) {
                        is ShelfItem.Book -> {
                            val dupTitle = vm.localBooks.count { it.title == item.summary.title } > 1
                            Column(verticalArrangement = Arrangement.spacedBy(1.dp)) {
                                Text(
                                    item.summary.title,
                                    style = MaterialTheme.typography.bodySmall.copy(fontWeight = FontWeight.Medium),
                                    maxLines = 2,
                                    overflow = TextOverflow.Ellipsis
                                )
                                if (dupTitle) {
                                    Text(
                                        item.summary.folderName,
                                        style = MaterialTheme.typography.labelSmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                }
                                val sub = if (!item.summary.hasServer) {
                                    "Nur auf diesem Gerät"
                                } else {
                                    item.summary.authors.firstOrNull().orEmpty()
                                }
                                if (sub.isNotEmpty()) {
                                    Text(
                                        sub,
                                        style = MaterialTheme.typography.labelSmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                }
                            }
                        }
                        ShelfItem.NewBook -> Text(
                            "Neues Buch …",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.primary
                        )
                        ShelfItem.LoadServer -> Text(
                            "Vom Server laden …",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.primary
                        )
                    }
                }
            }
        }
    }
}

@Composable
fun BookCoverView(
    book: LocalBookSummary,
    width: Dp,
    modifier: Modifier = Modifier
) {
    val shape = RoundedCornerShape(topStart = 2.dp, bottomStart = 2.dp, topEnd = 5.dp, bottomEnd = 5.dp)
    val bitmap = remember(book.coverFile?.absolutePath, book.coverLastModified) {
        book.coverFile?.takeIf { it.isFile }?.let { file ->
            try {
                val opts = BitmapFactory.Options().apply { inJustDecodeBounds = true }
                BitmapFactory.decodeFile(file.absolutePath, opts)
                var sample = 1
                while (maxOf(opts.outWidth, opts.outHeight) / sample > 900) sample *= 2
                BitmapFactory.decodeFile(file.absolutePath, BitmapFactory.Options().apply { inSampleSize = sample })
                    ?.asImageBitmap()
            } catch (_: Exception) {
                null
            }
        }
    }
    val aspect = 13.5f / 21f

    Box(
        modifier = modifier
            .width(width)
            .aspectRatio(aspect)
            .shadow(elevation = 6.dp, shape = shape, clip = false)
            .clip(shape)
            .border(0.5.dp, Color.Black.copy(alpha = 0.12f), shape)
    ) {
        if (bitmap != null) {
            Image(
                bitmap = bitmap,
                contentDescription = book.title,
                contentScale = ContentScale.Crop,
                modifier = Modifier.fillMaxSize()
            )
        } else {
            DrawnTitlePage(title = book.title, author = book.authors.firstOrNull())
        }

        // Left-edge subtle book spine shadow + crease highlight
        Box(
            modifier = Modifier
                .fillMaxHeight()
                .width((width * 0.07f).coerceAtLeast(4.dp))
                .background(
                    Brush.horizontalGradient(
                        0f to Color.Black.copy(alpha = 0.18f),
                        0.45f to Color.White.copy(alpha = 0.15f),
                        1f to Color.Black.copy(alpha = 0.06f)
                    )
                )
        )
    }
}

@Composable
private fun DrawnTitlePage(title: String, author: String?) {
    val (topColor, bottomColor) = ZadurColors.ShelfPapers[ZadurColors.paperIndexForTitle(title)]
    BoxWithConstraints(
        modifier = Modifier
            .fillMaxSize()
            .background(Brush.verticalGradient(listOf(topColor, bottomColor)))
    ) {
        val w = maxWidth
        val h = maxHeight
        Column(
            modifier = Modifier
                .align(Alignment.TopCenter)
                .padding(top = h * 0.28f, start = w * 0.12f, end = w * 0.12f),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(w * 0.06f)
        ) {
            Text(
                text = title,
                fontFamily = FontFamily.Serif,
                fontWeight = FontWeight.Medium,
                fontSize = (w.value * 0.105f).coerceIn(10f, 20f).sp,
                lineHeight = (w.value * 0.135f).coerceIn(13f, 25f).sp,
                color = Color(0xFF201B16),
                textAlign = TextAlign.Center,
                maxLines = 5,
                overflow = TextOverflow.Ellipsis
            )
            if (!author.isNullOrBlank()) {
                Text(
                    text = author,
                    fontFamily = FontFamily.Serif,
                    fontStyle = FontStyle.Italic,
                    fontSize = (w.value * 0.06f).coerceIn(8f, 13f).sp,
                    color = Color(0xFF6B6359),
                    textAlign = TextAlign.Center,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis
                )
            }
        }
        // Zadur's signature oxblood insertion cursor bar at bottom center
        Box(
            modifier = Modifier
                .align(Alignment.BottomCenter)
                .padding(bottom = h * 0.09f)
                .width(1.6.dp)
                .height((w * 0.11f).coerceAtLeast(10.dp))
                .background(ZadurColors.Oxblood)
        )
    }
}

@Composable
private fun EmptyShelfPlace(
    icon: androidx.compose.ui.graphics.vector.ImageVector,
    contentDescription: String,
    width: Dp,
    enabled: Boolean,
    onClick: () -> Unit
) {
    val strokeColor = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.45f)
    val fillColor = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.05f)
    Box(
        modifier = Modifier
            .width(width)
            .aspectRatio(13.5f / 21f)
            .clip(RoundedCornerShape(4.dp))
            .background(fillColor)
            .clickable(enabled = enabled, onClick = onClick),
        contentAlignment = Alignment.Center
    ) {
        Canvas(modifier = Modifier.fillMaxSize()) {
            drawRoundRect(
                color = strokeColor,
                style = Stroke(width = 1.2.dp.toPx(), pathEffect = PathEffect.dashPathEffect(floatArrayOf(12f, 9f))),
                cornerRadius = CornerRadius(4.dp.toPx())
            )
        }
        Icon(
            imageVector = icon,
            contentDescription = contentDescription,
            tint = MaterialTheme.colorScheme.primary,
            modifier = Modifier.size((width * 0.26f).coerceIn(22.dp, 36.dp))
        )
    }
}

@Composable
fun NewBookDialog(vm: ZadurViewModel, onDismiss: () -> Unit) {
    var title by remember { mutableStateOf("") }
    var author by remember { mutableStateOf(vm.authorName) }
    var email by remember { mutableStateOf(vm.authorEmail) }
    var language by remember { mutableStateOf("de") }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Neues Buch") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                OutlinedTextField(
                    value = title,
                    onValueChange = { title = it },
                    label = { Text("Titel") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    SingleChoiceSegmentedButtonRow(modifier = Modifier.fillMaxWidth()) {
                        listOf("de" to "Deutsch", "en" to "English").forEachIndexed { idx, (code, label) ->
                            SegmentedButton(
                                selected = language == code,
                                onClick = { language = code },
                                shape = SegmentedButtonDefaults.itemShape(idx, 2)
                            ) { Text(label) }
                        }
                    }
                }
                if (vm.authorName.isBlank()) {
                    OutlinedTextField(
                        value = author,
                        onValueChange = { author = it },
                        label = { Text("Wer schreibt (Name)") },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth()
                    )
                    OutlinedTextField(
                        value = email,
                        onValueChange = { email = it },
                        label = { Text("E-Mail (optional)") },
                        singleLine = true,
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Email),
                        modifier = Modifier.fillMaxWidth()
                    )
                }
                Text(
                    "Das Buch liegt lokal auf diesem Gerät mit seiner gesamten Geschichte. Einen Server kannst du später verbinden.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        },
        confirmButton = {
            Button(
                enabled = title.trim().isNotEmpty(),
                onClick = {
                    if (vm.authorName.isBlank() && author.isNotBlank()) {
                        vm.updateAuthor(author.trim(), email.trim())
                    }
                    onDismiss()
                    vm.createBook(title.trim(), language)
                }
            ) { Text("Anlegen") }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text("Abbrechen") }
        }
    )
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ServerSheetDialog(vm: ZadurViewModel, task: ServerTask, onDismiss: () -> Unit) {
    val isSsh = remember(vm.serverInputAddress) {
        val a = vm.serverInputAddress.trim().lowercase()
        a.startsWith("ssh://") || (!a.contains("://") && "@" in a && ":" in a)
    }
    val heading = when (task) {
        ServerTask.LOAD -> "Vom Server laden"
        ServerTask.CONNECT -> "Mit Server verbinden"
        ServerTask.CHANGE_ADDRESS -> "Neue Serveradresse"
    }
    val actionLabel = when (task) {
        ServerTask.LOAD -> "Laden"
        ServerTask.CONNECT -> "Verbinden und senden"
        ServerTask.CHANGE_ADDRESS -> "Adresse ändern & abgleichen"
    }

    ModalBottomSheet(
        onDismissRequest = { if (!vm.busy) onDismiss() },
        sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .imePadding()
                .navigationBarsPadding()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 20.dp, vertical = 8.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            Text(heading, style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.SemiBold)
            OutlinedTextField(
                value = vm.serverInputAddress,
                onValueChange = {
                    vm.serverInputAddress = it
                    vm.prefillLoginFor(it)
                },
                label = { Text("HTTPS-Adresse") },
                placeholder = { Text("https://server/ich/buch.git") },
                singleLine = true,
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri),
                modifier = Modifier.fillMaxWidth()
            )
            if (isSsh) {
                Text(
                    "Auf Android nutzt Zadur HTTPS mit Name und Zugriffstoken.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.error
                )
                TextButton(onClick = {
                    vm.serverInputAddress = convertSshToHttps(vm.serverInputAddress)
                    vm.prefillLoginFor(vm.serverInputAddress)
                }) { Text("https-Adresse übernehmen") }
            }
            OutlinedTextField(
                value = vm.loginNameInput,
                onValueChange = { vm.loginNameInput = it },
                label = { Text("Benutzername") },
                singleLine = true,
                modifier = Modifier.fillMaxWidth()
            )
            OutlinedTextField(
                value = vm.loginPasswordInput,
                onValueChange = { vm.loginPasswordInput = it },
                label = { Text("Passwort oder Zugriffstoken") },
                singleLine = true,
                visualTransformation = PasswordVisualTransformation(),
                modifier = Modifier.fillMaxWidth()
            )
            Text(
                "Zugangsdaten werden verschlüsselt im Android Keystore gespeichert.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            if (vm.busy) {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    CircularProgressIndicator(modifier = Modifier.size(16.dp), strokeWidth = 2.dp)
                    Text("Verbinde …", style = MaterialTheme.typography.bodySmall)
                }
            }
            Row(
                modifier = Modifier.fillMaxWidth().padding(top = 4.dp, bottom = 16.dp),
                horizontalArrangement = Arrangement.spacedBy(10.dp, Alignment.End)
            ) {
                TextButton(enabled = !vm.busy, onClick = onDismiss) { Text("Abbrechen") }
                Button(
                    enabled = !vm.busy && vm.serverInputAddress.isNotBlank() && !isSsh,
                    onClick = {
                        when (task) {
                            ServerTask.LOAD -> vm.cloneBookFromServer()
                            ServerTask.CONNECT -> vm.connectBookToServer()
                            ServerTask.CHANGE_ADDRESS -> vm.changeServerAddress()
                        }
                    }
                ) { Text(actionLabel) }
            }
        }
    }
}

private fun convertSshToHttps(address: String): String {
    val trimmed = address.trim()
    return if (trimmed.lowercase().startsWith("ssh://")) {
        try {
            val u = java.net.URI(trimmed)
            "https://${u.host}${u.path}"
        } catch (_: Exception) {
            trimmed
        }
    } else {
        val afterAt = trimmed.substringAfter('@')
        val host = afterAt.substringBefore(':')
        val path = afterAt.substringAfter(':').let { if (it.startsWith("/")) it else "/$it" }
        "https://$host$path"
    }
}

@Composable
fun LoginDialog(vm: ZadurViewModel) {
    val req = vm.loginRequest ?: return
    AlertDialog(
        onDismissRequest = { if (!vm.busy) vm.loginRequest = null },
        title = { Text("Anmeldung bei ${req.server}") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                OutlinedTextField(
                    value = vm.loginNameInput,
                    onValueChange = { vm.loginNameInput = it },
                    label = { Text("Name") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )
                OutlinedTextField(
                    value = vm.loginPasswordInput,
                    onValueChange = { vm.loginPasswordInput = it },
                    label = { Text("Passwort oder Zugriffstoken") },
                    singleLine = true,
                    visualTransformation = PasswordVisualTransformation(),
                    modifier = Modifier.fillMaxWidth()
                )
            }
        },
        confirmButton = {
            Button(
                enabled = !vm.busy && vm.loginPasswordInput.isNotEmpty(),
                onClick = {
                    val login = HttpLogin(vm.loginNameInput.trim(), vm.loginPasswordInput)
                    val action = req.pendingAction
                    vm.loginRequest = null
                    vm.sync(explicitLogin = login)
                }
            ) { Text("Anmelden und abgleichen") }
        },
        dismissButton = {
            TextButton(enabled = !vm.busy, onClick = { vm.loginRequest = null }) { Text("Abbrechen") }
        }
    )
}

@Composable
fun UntrustedCertDialog(vm: ZadurViewModel) {
    val ex = vm.untrustedCert ?: return
    val cert = ex.certificate
    AlertDialog(
        onDismissRequest = { vm.untrustedCert = null },
        icon = { Icon(Icons.Default.VerifiedUser, contentDescription = null) },
        title = {
            Text(if (ex.isChange) "Geändertes Server-Zertifikat!" else "Server-Zertifikat bestätigen")
        },
        text = {
            Column(
                modifier = Modifier.verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                Text(
                    if (ex.isChange) {
                        "${ex.server} weist sich mit einem anderen Zertifikat aus als bisher. Nur zustimmen, wenn der Server neu eingerichtet wurde."
                    } else {
                        "Dieses Gerät kennt die Ausstellerstelle des Zertifikats von ${ex.server} nicht."
                    },
                    style = MaterialTheme.typography.bodySmall
                )
                Text("Ausgestellt für: ${cert.subject}", style = MaterialTheme.typography.bodySmall, fontWeight = FontWeight.Medium)
                Text("Aussteller: ${cert.issuer}", style = MaterialTheme.typography.bodySmall)
                Text("SHA-256-Fingerabdruck:", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                Text(cert.fingerprint, style = MaterialTheme.typography.labelSmall, fontFamily = FontFamily.Monospace)
            }
        },
        confirmButton = {
            Button(onClick = { vm.acceptUntrustedCertificate() }) {
                Text(if (ex.isChange) "Neues Zertifikat annehmen" else "Zertifikat vertrauen")
            }
        },
        dismissButton = {
            TextButton(onClick = { vm.untrustedCert = null }) { Text("Abbrechen") }
        }
    )
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SettingsSheet(
    vm: ZadurViewModel,
    onDismiss: () -> Unit,
    onPickBackupToRestore: () -> Unit,
    onPickBackupFolder: () -> Unit
) {
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    val clipboard = LocalClipboardManager.current
    var name by remember { mutableStateOf(vm.authorName) }
    var email by remember { mutableStateOf(vm.authorEmail) }
    var agreedCerts by remember { mutableStateOf(ServerCertificates.agreed) }

    ModalBottomSheet(onDismissRequest = onDismiss, sheetState = sheetState) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 20.dp, vertical = 8.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp)
        ) {
            Text("Einstellungen", style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.SemiBold)

            // Author
            Text("Wer schreibt", style = MaterialTheme.typography.titleSmall, color = MaterialTheme.colorScheme.primary)
            OutlinedTextField(
                value = name,
                onValueChange = { name = it; vm.updateAuthor(it, email) },
                label = { Text("Name") },
                singleLine = true,
                modifier = Modifier.fillMaxWidth()
            )
            OutlinedTextField(
                value = email,
                onValueChange = { email = it; vm.updateAuthor(name, it) },
                label = { Text("E-Mail") },
                singleLine = true,
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Email),
                modifier = Modifier.fillMaxWidth()
            )

            HorizontalDivider()

            // Appearance
            Text("Darstellung & Textgröße", style = MaterialTheme.typography.titleSmall, color = MaterialTheme.colorScheme.primary)
            SingleChoiceSegmentedButtonRow(modifier = Modifier.fillMaxWidth()) {
                ThemeMode.entries.forEachIndexed { idx, mode ->
                    SegmentedButton(
                        selected = vm.themeMode == mode,
                        onClick = { vm.updateThemeMode(mode) },
                        shape = SegmentedButtonDefaults.itemShape(idx, ThemeMode.entries.size)
                    ) { Text(mode.label) }
                }
            }
            val pct = (vm.textScale * 100f).roundToInt()
            Text("Textgröße im Buch: $pct %", style = MaterialTheme.typography.bodyMedium)
            Slider(
                value = vm.textScale,
                onValueChange = { vm.updateTextScale((it * 10f).roundToInt() / 10f) },
                valueRange = 0.8f..2.0f,
                steps = 11
            )
            Text(
                "Es war einmal ein Buch.",
                fontFamily = FontFamily.Serif,
                fontSize = (18f * vm.textScale).coerceIn(12f, 38f).sp
            )

            HorizontalDivider()

            // Writing & sync toggles
            SettingSwitchRow(
                title = "Unbekannte Wörter markieren",
                subtitle = "Mit Android-Wörterbuch, Wiki-Namen und Buch-Wörterliste.",
                checked = vm.checkSpelling,
                onCheckedChange = vm::updateCheckSpelling
            )
            SettingSwitchRow(
                title = "Von selbst abgleichen",
                subtitle = "Beim Öffnen, nach dem Sichern und beim Verlassen der App.",
                checked = vm.syncsByItself,
                onCheckedChange = vm::updateSyncsByItself
            )
            SettingSwitchRow(
                title = "Versionen signieren (Ed25519)",
                subtitle = "Mit dem eigenen Schlüssel dieses Geräts (SSH-Format).",
                checked = vm.signingEnabled,
                onCheckedChange = vm::updateSigningEnabled
            )
            if (vm.signingEnabled) {
                val pub = remember { vm.devicePublicKey() }
                Text(
                    "Fingerabdruck: ${pub.fingerprint}",
                    style = MaterialTheme.typography.labelSmall,
                    fontFamily = FontFamily.Monospace,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                OutlinedButton(onClick = {
                    clipboard.setText(AnnotatedString(pub.line))
                    vm.showStatus("Öffentlicher Schlüssel kopiert")
                }) { Text("Öffentlichen Schlüssel kopieren") }
            }
            SettingSwitchRow(
                title = "Vertrauenswürdige Zeitstempel (RFC 3161)",
                subtitle = "DigiCert & Sectigo bestätigen nur die SHA-256-Prüfsumme, nie den Text.",
                checked = vm.timestampsEnabled,
                onCheckedChange = vm::updateTimestampsEnabled
            )

            if (agreedCerts.isNotEmpty()) {
                HorizontalDivider()
                Text("Bestätigte Server-Zertifikate", style = MaterialTheme.typography.titleSmall, color = MaterialTheme.colorScheme.primary)
                for (entry in agreedCerts) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text(entry.server, style = MaterialTheme.typography.bodyMedium)
                            Text(entry.certificate.fingerprint.take(32) + "…", style = MaterialTheme.typography.labelSmall, fontFamily = FontFamily.Monospace)
                        }
                        TextButton(onClick = {
                            ServerCertificates.forget(entry.server)
                            agreedCerts = ServerCertificates.agreed
                        }) { Text("Entfernen") }
                    }
                }
            }

            HorizontalDivider()

            // Backups & Restore
            Text("Backups & Beispielbuch", style = MaterialTheme.typography.titleSmall, color = MaterialTheme.colorScheme.primary)
            SettingSwitchRow(
                title = "Automatische Backups (täglich)",
                subtitle = "Behält die neuesten ${vm.backupKeepCount} Sicherungen (.crea.zip).",
                checked = vm.autoBackupEnabled,
                onCheckedChange = { vm.updateBackupSettings(it, vm.backupKeepCount) }
            )
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedButton(onClick = { onDismiss(); onPickBackupToRestore() }) {
                    Icon(Icons.Default.Restore, null, modifier = Modifier.size(18.dp))
                    Spacer(Modifier.width(6.dp))
                    Text("Backup wiederherstellen")
                }
            }
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedButton(onClick = onPickBackupFolder) {
                    Text(if (vm.backupTreeUri != null) "Backup-Ordner ändern …" else "Externen Backup-Ordner wählen …")
                }
            }
            TextButton(onClick = { vm.restoreSampleBook() }) {
                Text("Beispielbuch „Ein Sommer am See“ anlegen")
            }

            HorizontalDivider()

            // About & Protocol Log
            Text("Über Zadur für Android", style = MaterialTheme.typography.titleSmall, color = MaterialTheme.colorScheme.primary)
            Text(
                "Freie Software unter GNU GPLv3. Kompatibel mit Zadur für macOS, iPad/iPhone und Windows (.crea / .stet).\nEnthält CodeMirror 6 (MIT), Eclipse JGit (EDL), SnakeYAML (Apache-2.0), BouncyCastle (MIT) und CommonMark (BSD-2).",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )

            if (vm.protocolLog.isNotEmpty()) {
                Text("Protokoll", style = MaterialTheme.typography.titleSmall, color = MaterialTheme.colorScheme.primary)
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(8.dp))
                        .background(MaterialTheme.colorScheme.surfaceVariant)
                        .padding(10.dp),
                    verticalArrangement = Arrangement.spacedBy(4.dp)
                ) {
                    vm.protocolLog.take(20).forEach { line ->
                        Text(line, style = MaterialTheme.typography.labelSmall, fontFamily = FontFamily.Monospace)
                    }
                }
            }
            Spacer(Modifier.height(24.dp))
        }
    }
}

@Composable
private fun SettingSwitchRow(
    title: String,
    subtitle: String,
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clickable { onCheckedChange(!checked) }
            .padding(vertical = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween
    ) {
        Column(modifier = Modifier.weight(1f).padding(end = 12.dp)) {
            Text(title, style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.Medium)
            Text(subtitle, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        Switch(checked = checked, onCheckedChange = onCheckedChange)
    }
}
