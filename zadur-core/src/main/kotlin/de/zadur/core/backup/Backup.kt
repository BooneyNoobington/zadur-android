package de.zadur.core.backup

import de.zadur.core.git.RepositoryGuard
import de.zadur.core.model.Manifest
import de.zadur.core.model.SceneFile
import java.io.File
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale
import java.util.UUID

class BackupException(message: String) : Exception(message)

/** Full-book `.crea.zip` backups: atomic creation, verification, rotation, and safe restoration. */
object Backup {
    const val AUTOMATIC_INTERVAL_MILLIS: Long = 20L * 60 * 60 * 1000
    const val EXPLANATION =
        "Ein Backup ist eine einzige ZIP-Datei mit dem ganzen Buch: Historie, Experimente, Meilensteine, Feedback. Eine einzelne Datei verträgt sich mit Nextcloud, Google Drive & Co."

    const val SUFFIX = ".crea.zip"
    const val LEGACY_SUFFIX = ".stet.zip"
    val BOOK_EXTENSIONS = setOf("crea", "stet")

    private val stampFormatter: DateTimeFormatter =
        DateTimeFormatter.ofPattern("yyyy-MM-dd HHmm", Locale.US).withZone(ZoneId.systemDefault())

    data class Info(val file: File, val date: Instant, val size: Long) {
        val id: String get() = file.absolutePath
    }

    fun fileName(title: String, bookDir: File, date: Instant = Instant.now()): String =
        "${prefix(title, bookDir)}${stampFormatter.format(date)}$SUFFIX"

    fun prefix(title: String, bookDir: File): String {
        val folder = bookDir.nameWithoutExtension
        return plainPrefix(title, bookDir, if (isNamedLike(folder, title)) null else folder)
    }

    private fun plainPrefix(title: String, bookDir: File, folder: String? = null): String {
        val baseTitle = title.ifEmpty { bookDir.nameWithoutExtension }
        val combined = baseTitle + (folder?.let { " ($it)" } ?: "")
        val safe = combined.replace('/', '-').replace(':', '-').replace('\\', '-')
        return "$safe – Backup "
    }

    private fun isNamedLike(folder: String, title: String): Boolean {
        if (title.isEmpty()) return true
        val norm: (String) -> String = { s -> s.lowercase().filter { it.isLetterOrDigit() } }
        return norm(folder) == norm(title)
    }

    fun freeFile(folder: File, title: String, bookDir: File, date: Instant = Instant.now()): File {
        if (!folder.isDirectory) {
            throw BackupException("Der Backup-Ordner „${folder.absolutePath}“ ist nicht erreichbar.")
        }
        val name = fileName(title, bookDir, date)
        var target = File(folder, name)
        var counter = 2
        while (target.exists()) {
            target = File(folder, name.replace(SUFFIX, " ($counter)$SUFFIX"))
            counter++
        }
        return target
    }

    fun list(folder: File, title: String, bookDir: File): List<Info> {
        if (!folder.isDirectory) return emptyList()
        val pref = prefix(title, bookDir)
        val plain = plainPrefix(title, bookDir)
        val files = folder.listFiles()?.filter { it.isFile } ?: return emptyList()
        return files.filter { f ->
            val name = f.name
            if (!name.endsWith(SUFFIX) && !name.endsWith(LEGACY_SUFFIX)) return@filter false
            if (name.startsWith(plain)) {
                ZipCheck.firstFolderName(f)?.let { it == bookDir.nameWithoutExtension } ?: (plain == pref)
            } else {
                name.startsWith(pref)
            }
        }.map { f ->
            val usedPrefix = if (f.name.startsWith(plain)) plain else pref
            val stampStr = f.name.removePrefix(usedPrefix).take(15)
            val date = try {
                java.time.LocalDateTime.parse(stampStr, DateTimeFormatter.ofPattern("yyyy-MM-dd HHmm", Locale.US))
                    .atZone(ZoneId.systemDefault()).toInstant()
            } catch (_: Exception) {
                Instant.ofEpochMilli(f.lastModified())
            }
            Info(f, date, f.length())
        }.sortedWith(compareByDescending<Info> { it.date }.thenByDescending { it.file.name })
    }

    fun rotate(folder: File, title: String, bookDir: File, keep: Int): List<File> {
        val old = list(folder, title, bookDir).drop(maxOf(1, keep)).map { it.file }
        for (f in old) f.delete()
        return old
    }

    /** Packs `bookDir` into a verified temporary ZIP file. Caller moves it and deletes parent work dir. */
    fun pack(bookDir: File, tempRoot: File): File {
        val work = File(tempRoot, "zadur-backup-${UUID.randomUUID()}").apply { mkdirs() }
        return try {
            val zip = File(work, "backup.zip")
            ZipCheck.packDirectory(bookDir, zip) { rel ->
                rel == SceneFile.DEVICE_FOLDER || rel.startsWith("${SceneFile.DEVICE_FOLDER}/") ||
                    rel.substringAfterLast('/') == ".DS_Store"
            }
            ZipCheck.verify(zip)
            zip
        } catch (e: Exception) {
            work.deleteRecursively()
            throw BackupException("Backup fehlgeschlagen: ${e.message}")
        }
    }

    /** Safely unpacks a `.crea.zip` or `.stet.zip` backup into `libraryDir`, sanitizing `.git/config`. */
    fun unpack(zipFile: File, libraryDir: File, tempRoot: File): File {
        val work = File(tempRoot, "zadur-restore-${UUID.randomUUID()}").apply { mkdirs() }
        try {
            try {
                ZipCheck.verify(zipFile)
                ZipCheck.extract(zipFile, work)
            } catch (_: Exception) {
                throw BackupException("Das Backup „${zipFile.name}“ ist beschädigt.")
            }
            val inside = work.listFiles()?.firstOrNull { dir ->
                dir.isDirectory && dir.extension.lowercase() in BOOK_EXTENSIONS && File(dir, Manifest.FILE_NAME).isFile
            } ?: throw BackupException("In „${zipFile.name}“ steckt kein Zadur-Buch.")

            RepositoryGuard.sanitize(inside)
            libraryDir.mkdirs()
            var target = File(libraryDir, inside.name)
            var counter = 2
            while (target.exists()) {
                val suffixNum = if (counter > 2) " ${counter - 1}" else ""
                target = File(libraryDir, "${inside.nameWithoutExtension} (wiederhergestellt$suffixNum).${inside.extension}")
                counter++
            }
            if (!inside.renameTo(target)) {
                inside.copyRecursively(target, overwrite = true)
            }
            return target
        } finally {
            work.deleteRecursively()
        }
    }
}
