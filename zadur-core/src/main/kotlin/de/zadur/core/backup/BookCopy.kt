package de.zadur.core.backup

import de.zadur.core.git.JGitEngine
import de.zadur.core.model.SceneFile
import de.zadur.core.model.Slug
import java.io.File
import java.util.UUID

/** "Sichern unter …": atomic full copy of a book with history & integrity verification. */
object BookCopy {
    suspend fun copy(
        sourceDir: File,
        libraryDir: File,
        folderLabel: String,
        disconnectServer: Boolean
    ): File {
        val base = Slug.make(folderLabel.trim().ifEmpty { "${sourceDir.nameWithoutExtension}-Kopie" })
        var target = File(libraryDir, "$base.crea")
        var counter = 2
        while (target.exists()) {
            target = File(libraryDir, "$base-$counter.crea")
            counter++
        }
        val staging = File(libraryDir, ".zadur-copy-${UUID.randomUUID()}")
        try {
            staging.mkdirs()
            copyTree(sourceDir, staging)
            if (disconnectServer) {
                JGitEngine.open(staging).use { engine ->
                    engine.removeRemote("origin")
                }
            }
            val problem = JGitEngine.open(staging).use { it.integrityProblem() }
            if (problem != null) {
                throw IllegalStateException("Kopie unvollständig: $problem")
            }
            if (!staging.renameTo(target)) {
                staging.copyRecursively(target, overwrite = true)
                staging.deleteRecursively()
            }
            return target
        } catch (e: Exception) {
            staging.deleteRecursively()
            throw e
        }
    }

    private fun copyTree(src: File, dst: File) {
        val children = src.listFiles() ?: return
        for (child in children) {
            if (child.name == SceneFile.DEVICE_FOLDER || child.name == ".DS_Store") continue
            val out = File(dst, child.name)
            if (child.isDirectory) {
                out.mkdirs()
                copyTree(child, out)
            } else if (child.isFile) {
                child.copyTo(out, overwrite = true)
            }
        }
    }
}
