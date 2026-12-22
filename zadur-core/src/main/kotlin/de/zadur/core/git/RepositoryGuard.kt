package de.zadur.core.git

import org.eclipse.jgit.storage.file.FileBasedConfig
import org.eclipse.jgit.util.FS
import java.io.File

/**
 * Strips dangerous entries from `.git/config` when opening a book that might come from someone else
 * (e.g., restored backup or copied folder).
 */
object RepositoryGuard {
    private val dangerousCoreKeys = setOf(
        "hooksPath", "fsmonitor", "sshCommand", "editor", "pager", "askPass"
    )
    private val dangerousSections = setOf(
        "filter", "diff", "merge", "credential", "alias", "include", "includeIf", "gpg", "url"
    )

    fun sanitize(bookDir: File) {
        val configFile = File(File(bookDir, ".git"), "config")
        if (!configFile.isFile) return
        try {
            val config = FileBasedConfig(configFile, FS.DETECTED)
            config.load()
            var changed = false
            for (key in dangerousCoreKeys) {
                if (config.getString("core", null, key) != null) {
                    config.unset("core", null, key)
                    changed = true
                }
            }
            for (section in dangerousSections) {
                if (config.getNames(section).isNotEmpty()) {
                    config.unsetSection(section, null)
                    changed = true
                }
                for (sub in config.getSubsections(section).toList()) {
                    config.unsetSection(section, sub)
                    changed = true
                }
            }
            if (changed) config.save()
        } catch (_: Exception) {
        }
    }
}
