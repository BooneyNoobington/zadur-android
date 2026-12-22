package de.zadur.core.backup

import java.io.BufferedInputStream
import java.io.BufferedOutputStream
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.nio.file.Files
import java.util.zip.CRC32
import java.util.zip.ZipEntry
import java.util.zip.ZipFile
import java.util.zip.ZipInputStream
import java.util.zip.ZipOutputStream

class ZipSecurityException(message: String) : Exception(message)

/** Safe ZIP packing, verification, and extraction (prevents Zip-Slip, symlinks, and zip bombs). */
object ZipCheck {
    private const val MAX_TOTAL_BYTES = 1024L * 1024L * 1024L // 1 GB
    private const val MAX_ENTRY_COUNT = 50_000

    fun packDirectory(rootDir: File, targetZip: File, exclude: (relativePath: String) -> Boolean) {
        val rootName = rootDir.name
        ZipOutputStream(BufferedOutputStream(FileOutputStream(targetZip))).use { zos ->
            fun walk(dir: File, relPrefix: String) {
                val children = dir.listFiles()?.sortedBy { it.name } ?: return
                for (child in children) {
                    if (Files.isSymbolicLink(child.toPath())) continue
                    val rel = if (relPrefix.isEmpty()) child.name else "$relPrefix/${child.name}"
                    if (exclude(rel)) continue
                    val entryName = "$rootName/$rel"
                    if (child.isDirectory) {
                        val entry = ZipEntry("$entryName/").apply { time = child.lastModified() }
                        zos.putNextEntry(entry)
                        zos.closeEntry()
                        walk(child, rel)
                    } else if (child.isFile) {
                        val entry = ZipEntry(entryName).apply { time = child.lastModified() }
                        zos.putNextEntry(entry)
                        FileInputStream(child).use { it.copyTo(zos) }
                        zos.closeEntry()
                    }
                }
            }
            walk(rootDir, "")
        }
    }

    fun verify(zipFile: File) {
        var totalBytes = 0L
        var count = 0
        val buffer = ByteArray(8192)
        ZipFile(zipFile).use { zf ->
            val entries = zf.entries()
            while (entries.hasMoreElements()) {
                val entry = entries.nextElement()
                count++
                if (count > MAX_ENTRY_COUNT) throw ZipSecurityException("Zu viele Einträge in der ZIP-Datei.")
                validateEntryName(entry.name)
                if (!entry.isDirectory) {
                    val crc = CRC32()
                    zf.getInputStream(entry).use { input ->
                        while (true) {
                            val n = input.read(buffer)
                            if (n <= 0) break
                            crc.update(buffer, 0, n)
                            totalBytes += n
                            if (totalBytes > MAX_TOTAL_BYTES) throw ZipSecurityException("ZIP-Archiv überschreitet Größenlimit.")
                        }
                    }
                    if (entry.crc != -1L && crc.value != entry.crc) {
                        throw ZipSecurityException("Prüfsumme für „${entry.name}“ stimmt nicht.")
                    }
                }
            }
        }
    }

    fun extract(zipFile: File, destDir: File) {
        destDir.mkdirs()
        val destCanonical = destDir.canonicalFile
        var totalBytes = 0L
        var count = 0
        val buffer = ByteArray(8192)

        ZipInputStream(BufferedInputStream(FileInputStream(zipFile))).use { zis ->
            while (true) {
                val entry = zis.nextEntry ?: break
                count++
                if (count > MAX_ENTRY_COUNT) throw ZipSecurityException("Zu viele Einträge in der ZIP-Datei.")
                validateEntryName(entry.name)
                val outFile = File(destCanonical, entry.name)
                val outCanonical = outFile.canonicalFile
                if (!outCanonical.path.startsWith(destCanonical.path + File.separator) && outCanonical != destCanonical) {
                    throw ZipSecurityException("Ungültiger Pfad in ZIP-Datei: ${entry.name}")
                }
                if (entry.isDirectory) {
                    outCanonical.mkdirs()
                } else {
                    outCanonical.parentFile?.mkdirs()
                    BufferedOutputStream(FileOutputStream(outCanonical)).use { out ->
                        while (true) {
                            val n = zis.read(buffer)
                            if (n <= 0) break
                            out.write(buffer, 0, n)
                            totalBytes += n
                            if (totalBytes > MAX_TOTAL_BYTES) throw ZipSecurityException("ZIP-Archiv überschreitet Größenlimit.")
                        }
                    }
                }
                zis.closeEntry()
            }
        }
    }

    fun firstFolderName(zipFile: File): String? = try {
        ZipFile(zipFile).use { zf ->
            val first = zf.entries().takeIf { it.hasMoreElements() }?.nextElement() ?: return null
            val top = first.name.substringBefore('/')
            val dot = top.lastIndexOf('.')
            if (dot > 0) top.substring(0, dot) else top
        }
    } catch (_: Exception) {
        null
    }

    private fun validateEntryName(name: String) {
        if (name.isEmpty() || name.startsWith("/") || name.startsWith("\\") || '\u0000' in name) {
            throw ZipSecurityException("Ungültiger Eintrag: $name")
        }
        val normalized = name.replace('\\', '/')
        val parts = normalized.split('/')
        if (parts.any { it == ".." }) {
            throw ZipSecurityException("Pfad außerhalb des Archivs: $name")
        }
    }
}
