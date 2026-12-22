package de.zadur.core.git

import de.zadur.core.crypto.SignatureInfo
import de.zadur.core.crypto.SshPublicKey
import java.time.Instant

/** A version (or snapshot) read from git / JGit. */
data class GitCommit(
    val hash: String,
    val parents: List<String>,
    val date: Instant,
    val author: String,
    val email: String = "",
    val subject: String,
    val body: String,
    val note: String? = null,
    val path: String? = null
) {
    val shortHash: String get() = hash.take(7)
    val message: String get() = if (body.isEmpty()) subject else "$subject\n\n$body"

    /** Extracts `Crea-` and legacy `Stet-` trailers; `Crea-` wins on conflict. */
    val trailers: Map<String, String>
        get() {
            val result = LinkedHashMap<String, String>()
            val fromCrea = HashSet<String>()
            for (line in body.split('\n')) {
                val prefix = when {
                    line.startsWith(TRAILER_PREFIX) -> TRAILER_PREFIX
                    line.startsWith(LEGACY_TRAILER_PREFIX) -> LEGACY_TRAILER_PREFIX
                    else -> continue
                }
                val colon = line.indexOf(':')
                if (colon < prefix.length) continue
                val key = line.substring(prefix.length, colon)
                val value = line.substring(colon + 1).trim()
                if (prefix == TRAILER_PREFIX) {
                    fromCrea.add(key)
                } else if (key in fromCrea) {
                    continue
                }
                result[key] = value
            }
            return result
        }

    companion object {
        const val TRAILER_PREFIX = "Crea-"
        const val LEGACY_TRAILER_PREFIX = "Stet-"
    }
}

data class GitTag(
    val name: String,
    val commit: String,
    val date: Instant,
    val message: String
) {
    val subject: String
        get() = message.split("\n\n").firstOrNull()?.replace('\n', ' ')?.trim() ?: ""

    val body: String
        get() = message.split("\n\n").drop(1).joinToString("\n\n").trim()
}

data class AheadBehind(val ahead: Int, val behind: Int)

/** Abstraction over git operations shared by BookVersions, BookStamps, and WritingStats. */
interface GitEngine {
    suspend fun resolve(revision: String): String?
    suspend fun show(path: String, revision: String): ByteArray?
    suspend fun log(
        revisions: List<String>,
        hiding: String? = null,
        path: String? = null,
        followRenames: Boolean = false,
        limit: Int? = null
    ): List<GitCommit>

    suspend fun log(
        revision: String,
        hiding: String? = null,
        path: String? = null,
        followRenames: Boolean = false,
        limit: Int? = null
    ): List<GitCommit> = log(listOf(revision), hiding, path, followRenames, limit)

    suspend fun references(underPrefix: String): List<String>
    suspend fun files(atRevision: String): Map<String, String>
    suspend fun blobs(ids: Collection<String>): Map<String, ByteArray>
    suspend fun isAncestor(ancestor: String, ofCommit: String): Boolean
    suspend fun workingTree(): String
    suspend fun commit(tree: String, parents: List<String>, message: String, fallbackName: String): String
    suspend fun setReference(name: String, commit: String)

    // Branches and tags
    suspend fun currentBranch(): String?
    suspend fun aheadBehind(revision: String, other: String): AheadBehind?
    suspend fun mergeBase(revision: String, other: String): String?
    suspend fun branchDescription(branch: String): String?
    suspend fun setBranchDescription(branch: String, text: String)
    suspend fun createBranch(name: String, atRevision: String)
    suspend fun renameBranch(name: String, newName: String)
    suspend fun switchBranch(branch: String)
    suspend fun fastForward(commit: String)
    suspend fun tags(underPrefix: String): List<GitTag>
    suspend fun createTag(name: String, atRevision: String, message: String, fallbackName: String)

    // Notes and signatures
    suspend fun notes(inRef: String): Map<String, String>
    suspend fun setNote(text: String, onCommit: String, inRef: String, fallbackName: String)
    suspend fun mergeNotes(otherRef: String, intoRef: String, fallbackName: String)
    suspend fun signatures(revisions: List<String>, knownKeys: List<SshPublicKey>): Map<String, SignatureInfo>
}
