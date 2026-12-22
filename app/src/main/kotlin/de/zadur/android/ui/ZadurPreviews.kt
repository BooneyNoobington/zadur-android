package de.zadur.android.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import de.zadur.android.platform.ThemeMode
import de.zadur.android.ui.library.BookCoverView
import de.zadur.android.ui.sheets.WordDiffText
import de.zadur.android.ui.theme.ZadurTheme
import de.zadur.core.git.LocalBookSummary
import de.zadur.core.model.WordDiff
import java.io.File

@Preview(showBackground = true, widthDp = 380)
@Composable
fun ZadurBookshelfPreview() {
    ZadurTheme(mode = ThemeMode.LIGHT) {
        Surface(color = MaterialTheme.colorScheme.background) {
            Row(
                modifier = Modifier.fillMaxWidth().padding(20.dp),
                horizontalArrangement = Arrangement.spacedBy(18.dp)
            ) {
                BookCoverView(
                    book = LocalBookSummary(
                        dir = File("ein-sommer-am-see.crea"),
                        title = "Ein Sommer am See",
                        authors = listOf("Zadur"),
                        coverFile = null,
                        coverLastModified = null,
                        hasServer = false,
                        serverAddress = null
                    ),
                    width = 140.dp
                )
                BookCoverView(
                    book = LocalBookSummary(
                        dir = File("der-leuchtturm.crea"),
                        title = "Der Leuchtturm im Nebel",
                        authors = listOf("Erika Muster"),
                        coverFile = null,
                        coverLastModified = null,
                        hasServer = true,
                        serverAddress = "https://git.example.de/erika/leuchtturm.git"
                    ),
                    width = 140.dp
                )
            }
        }
    }
}

@Preview(showBackground = true, widthDp = 380)
@Composable
fun ZadurDiffPreview() {
    ZadurTheme(mode = ThemeMode.LIGHT) { isDark ->
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .background(MaterialTheme.colorScheme.surface)
                .padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Text("Vergleich mit vorheriger Fassung", style = MaterialTheme.typography.titleMedium)
            WordDiffText(
                segments = WordDiff.diff(
                    "Der Bus hielt einmal am Tag am See, und Lene stieg aus.",
                    "Der Bus hielt nur einmal am Tag am See, und Lene war die Einzige, die ausstieg."
                ),
                isDark = isDark
            )
        }
    }
}
