package de.zadur.core.git

import de.zadur.core.crypto.ServerCertificate
import de.zadur.core.crypto.ServerCertificates
import de.zadur.core.crypto.SignatureInfo
import de.zadur.core.crypto.SshPublicKey
import de.zadur.core.crypto.SshSignature
import de.zadur.core.crypto.SshSigner
import de.zadur.core.crypto.UntrustedCertificateException
import de.zadur.core.model.ConflictResolution
import de.zadur.core.model.ConflictSegment
import de.zadur.core.model.Manifest
import de.zadur.core.model.ManifestMerger
import de.zadur.core.model.MergeConflict
import de.zadur.core.model.MergeDecisions
import de.zadur.core.model.SceneFile
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import org.eclipse.jgit.api.Git
import org.eclipse.jgit.api.ResetCommand
import org.eclipse.jgit.diff.RawText
import org.eclipse.jgit.diff.RawTextComparator
import org.eclipse.jgit.dircache.DirCache
import org.eclipse.jgit.dircache.DirCacheEntry
import org.eclipse.jgit.dircache.DirCacheCheckout
import org.eclipse.jgit.ignore.FastIgnoreRule
import org.eclipse.jgit.lib.CommitBuilder
import org.eclipse.jgit.lib.Constants
import org.eclipse.jgit.lib.FileMode
import org.eclipse.jgit.lib.GpgSignature
import org.eclipse.jgit.lib.ObjectId
import org.eclipse.jgit.lib.PersonIdent
import org.eclipse.jgit.lib.Repository
import org.eclipse.jgit.lib.TagBuilder
import org.eclipse.jgit.merge.MergeAlgorithm
import org.eclipse.jgit.merge.MergeFormatter
import org.eclipse.jgit.notes.NoteMap
import org.eclipse.jgit.revwalk.RevCommit
import org.eclipse.jgit.revwalk.RevSort
import org.eclipse.jgit.revwalk.RevWalk
import org.eclipse.jgit.revwalk.filter.RevFilter
import org.eclipse.jgit.storage.file.FileBasedConfig
import org.eclipse.jgit.storage.file.FileRepositoryBuilder
import org.eclipse.jgit.transport.CredentialsProvider
import org.eclipse.jgit.transport.HttpTransport
import org.eclipse.jgit.transport.RefSpec
import org.eclipse.jgit.transport.TransportHttp
import org.eclipse.jgit.transport.URIish
import org.eclipse.jgit.transport.UsernamePasswordCredentialsProvider
import org.eclipse.jgit.transport.http.HttpConnection
import org.eclipse.jgit.transport.http.JDKHttpConnectionFactory
import org.eclipse.jgit.treewalk.TreeWalk
import org.eclipse.jgit.treewalk.filter.AndTreeFilter
import org.eclipse.jgit.treewalk.filter.PathFilter
import org.eclipse.jgit.treewalk.filter.TreeFilter
import org.eclipse.jgit.util.FS
import org.eclipse.jgit.util.SystemReader
import java.io.ByteArrayOutputStream
import java.io.Closeable
import java.io.File
import java.net.Proxy
import java.net.URI
import java.net.URL
import java.security.KeyStore
import java.security.SecureRandom
import java.security.cert.CertificateException
import java.security.cert.X509Certificate
import java.time.Instant
import java.time.ZoneOffset
import java.util.Date
import java.util.TimeZone
import javax.net.ssl.HostnameVerifier
import javax.net.ssl.HttpsURLConnection
import javax.net.ssl.SSLContext
import javax.net.ssl.TrustManagerFactory
import javax.net.ssl.X509TrustManager

data class GitAuthor(val name: String, val email: String)

data class HttpLogin(val username: String, val password: String)

class HttpAuthRequiredException(val server: String, message: String = "Anmeldung bei $server erforderlich.") :
    Exception(message)

/** Pending in-memory merge result before writing anything to the working tree. */
data class InMemoryMergeResult(
    val oursRev: String,
    val theirsRev: String,
    val baseRev: String?,
    val mergedFiles: Map<String, ByteArray>,
    val deletedPaths: Set<String>,
    val conflicts: List<MergeConflict>,
    val oursFiles: Map<String, ByteArray>,
    val theirsFiles: Map<String, ByteArray>,
    val mergedManifest: Manifest?,
    val oursManifest: Manifest?,
    val theirsManifest: Manifest?
) {
    val hasConflicts: Boolean get() = conflicts.isNotEmpty()
}

/** Pure-JVM/Android Eclipse JGit implementation of Zadur's GitEngine + HTTPS sync + in-memory 3-way merge. */
class JGitEngine private constructor(
    val bookDir: File,
    private val repo: Repository
) : GitEngine, Closeable {

    private val mutex = Mutex()

    @Volatile var authorProvider: () -> GitAuthor? = { null }
    @Volatile var signerProvider: () -> SshSigner? = { null }

    override fun close() {
        repo.close()
    }

    private fun personIdent(fallbackName: String): PersonIdent {
        val a = authorProvider()
        val name = a?.name?.trim()?.takeIf { it.isNotEmpty() } ?: fallbackName.ifBlank { "Zadur" }
        val email = a?.email?.trim()?.takeIf { it.isNotEmpty() } ?: "zadur@local"
        return PersonIdent(name, email, Date(), TimeZone.getDefault())
    }

    // ---- GitEngine implementation ----

    override suspend fun resolve(revision: String): String? = withIoLock {
        try {
            repo.resolve(revision)?.name
        } catch (_: Exception) {
            null
        }
    }

    override suspend fun show(path: String, revision: String): ByteArray? = withIoLock {
        try {
            val oid = repo.resolve(revision) ?: return@withIoLock null
            RevWalk(repo).use { rw ->
                val tree = rw.parseCommit(oid).tree
                TreeWalk.forPath(repo, path, tree)?.use { tw ->
                    repo.open(tw.getObjectId(0)).bytes
                }
            }
        } catch (_: Exception) {
            null
        }
    }

    override suspend fun log(
        revisions: List<String>,
        hiding: String?,
        path: String?,
        followRenames: Boolean,
        limit: Int?
    ): List<GitCommit> = withIoLock {
        val notesMap = loadNoteMap("refs/notes/commits")
        RevWalk(repo).use { rw ->
            rw.sort(RevSort.COMMIT_TIME_DESC)
            var addedAny = false
            for (rev in revisions) {
                val oid = try { repo.resolve(rev) } catch (_: Exception) { null } ?: continue
                try {
                    rw.markStart(rw.parseCommit(oid))
                    addedAny = true
                } catch (_: Exception) {
                }
            }
            if (!addedAny) return@withIoLock emptyList()

            if (hiding != null) {
                val hideOid = try { repo.resolve(hiding) } catch (_: Exception) { null }
                if (hideOid != null) {
                    try {
                        rw.markUninteresting(rw.parseCommit(hideOid))
                    } catch (_: Exception) {
                    }
                }
            }
            if (path != null) {
                rw.treeFilter = AndTreeFilter.create(PathFilter.create(path), TreeFilter.ANY_DIFF)
            }

            val out = mutableListOf<GitCommit>()
            for (rc in rw) {
                val full = rc.fullMessage.replace("\r\n", "\n").trimEnd()
                val splitIdx = full.indexOf("\n\n")
                val subject = (if (splitIdx >= 0) full.substring(0, splitIdx) else full).replace('\n', ' ').trim()
                val body = if (splitIdx >= 0) full.substring(splitIdx + 2).trim() else ""
                val note = notesMap?.get(rc.id)?.let { blobId ->
                    try { repo.open(blobId).bytes.toString(Charsets.UTF_8).trimEnd() } catch (_: Exception) { null }
                }
                val authorIdent = rc.authorIdent
                val date = Instant.ofEpochSecond(rc.commitTime.toLong())
                out.add(
                    GitCommit(
                        hash = rc.name,
                        parents = rc.parents.map { it.name },
                        date = authorIdent?.`when`?.toInstant() ?: date,
                        author = authorIdent?.name.orEmpty(),
                        email = authorIdent?.emailAddress.orEmpty(),
                        subject = subject,
                        body = body,
                        note = note,
                        path = path
                    )
                )
                if (limit != null && out.size >= limit) break
            }
            out
        }
    }

    override suspend fun references(underPrefix: String): List<String> = withIoLock {
        repo.refDatabase.getRefsByPrefix(underPrefix).map { it.name }.sorted()
    }

    override suspend fun files(atRevision: String): Map<String, String> = withIoLock {
        val oid = repo.resolve(atRevision) ?: return@withIoLock emptyMap()
        val result = LinkedHashMap<String, String>()
        RevWalk(repo).use { rw ->
            val tree = rw.parseTree(oid)
            TreeWalk(repo).use { tw ->
                tw.addTree(tree)
                tw.isRecursive = true
                while (tw.next()) {
                    if (!tw.isSubtree) {
                        result[tw.pathString] = tw.getObjectId(0).name
                    }
                }
            }
        }
        result
    }

    override suspend fun blobs(ids: Collection<String>): Map<String, ByteArray> = withIoLock {
        val out = LinkedHashMap<String, ByteArray>()
        repo.newObjectReader().use { reader ->
            for (hex in ids) {
                try {
                    val oid = ObjectId.fromString(hex)
                    if (reader.has(oid)) {
                        out[hex] = reader.open(oid).bytes
                    }
                } catch (_: Exception) {
                }
            }
        }
        out
    }

    override suspend fun isAncestor(ancestor: String, ofCommit: String): Boolean = withIoLock {
        try {
            val aOid = repo.resolve(ancestor) ?: return@withIoLock false
            val cOid = repo.resolve(ofCommit) ?: return@withIoLock false
            RevWalk(repo).use { rw ->
                rw.isMergedInto(rw.parseCommit(aOid), rw.parseCommit(cOid))
            }
        } catch (_: Exception) {
            false
        }
    }

    override suspend fun workingTree(): String = withIoLock {
        buildWorkingTreeOid().name
    }

    /** Builds a Git tree object directly from disk into an in-memory DirCache without touching `.git/index`. */
    private fun buildWorkingTreeOid(): ObjectId {
        val ignoreRules = loadIgnoreRules()
        val cache = DirCache.newInCore()
        val builder = cache.builder()
        repo.newObjectInserter().use { inserter ->
            fun walk(dir: File, relPrefix: String) {
                val entries = dir.listFiles()?.sortedBy { it.name } ?: return
                for (child in entries) {
                    val name = child.name
                    if (name == ".git" || name == SceneFile.DEVICE_FOLDER || name == ".DS_Store") continue
                    val rel = if (relPrefix.isEmpty()) name else "$relPrefix/$name"
                    if (isIgnored(rel, child.isDirectory, ignoreRules)) continue
                    if (child.isDirectory) {
                        walk(child, rel)
                    } else if (child.isFile) {
                        val bytes = child.readBytes()
                        val blobId = inserter.insert(Constants.OBJ_BLOB, bytes)
                        val dce = DirCacheEntry(rel).apply {
                            fileMode = FileMode.REGULAR_FILE
                            setObjectId(blobId)
                            setLength(bytes.size.toLong())
                            setLastModified(Instant.ofEpochMilli(child.lastModified()))
                        }
                        builder.add(dce)
                    }
                }
            }
            walk(bookDir, "")
            builder.finish()
            val treeId = cache.writeTree(inserter)
            inserter.flush()
            return treeId
        }
    }

    private fun loadIgnoreRules(): List<FastIgnoreRule> {
        val gitignore = File(bookDir, ".gitignore")
        if (!gitignore.isFile) return emptyList()
        return gitignore.readLines(Charsets.UTF_8)
            .map { it.trim() }
            .filter { it.isNotEmpty() && !it.startsWith("#") }
            .map { FastIgnoreRule(it) }
    }

    private fun isIgnored(relPath: String, isDir: Boolean, rules: List<FastIgnoreRule>): Boolean {
        var ignored = false
        for (rule in rules) {
            if (rule.isMatch(relPath, isDir)) {
                ignored = rule.result
            }
        }
        return ignored
    }

    override suspend fun commit(tree: String, parents: List<String>, message: String, fallbackName: String): String =
        withIoLock {
            val ident = personIdent(fallbackName)
            val cb = CommitBuilder().apply {
                setTreeId(ObjectId.fromString(tree))
                setParentIds(parents.map { ObjectId.fromString(it) })
                author = ident
                committer = ident
                this.message = message
            }
            repo.newObjectInserter().use { inserter ->
                val oid = inserter.insert(cb)
                inserter.flush()
                oid.name
            }
        }

    override suspend fun setReference(name: String, commit: String) = withIoLock {
        val upd = repo.updateRef(name)
        upd.setNewObjectId(ObjectId.fromString(commit))
        upd.isForceUpdate = true
        upd.update()
        Unit
    }

    override suspend fun currentBranch(): String? = withIoLock {
        val head = repo.exactRef(Constants.HEAD) ?: return@withIoLock null
        if (!head.isSymbolic) return@withIoLock null
        head.target.name.removePrefix("refs/heads/")
    }

    override suspend fun aheadBehind(revision: String, other: String): AheadBehind? = withIoLock {
        try {
            val aOid = repo.resolve(revision) ?: return@withIoLock null
            val bOid = repo.resolve(other) ?: return@withIoLock null
            val ahead = countExclusive(aOid, bOid)
            val behind = countExclusive(bOid, aOid)
            AheadBehind(ahead, behind)
        } catch (_: Exception) {
            null
        }
    }

    private fun countExclusive(include: ObjectId, exclude: ObjectId): Int = RevWalk(repo).use { rw ->
        rw.markStart(rw.parseCommit(include))
        rw.markUninteresting(rw.parseCommit(exclude))
        var count = 0
        for (c in rw) count++
        count
    }

    override suspend fun mergeBase(revision: String, other: String): String? = withIoLock {
        try {
            val a = repo.resolve(revision) ?: return@withIoLock null
            val b = repo.resolve(other) ?: return@withIoLock null
            RevWalk(repo).use { rw ->
                rw.revFilter = RevFilter.MERGE_BASE
                rw.markStart(rw.parseCommit(a))
                rw.markStart(rw.parseCommit(b))
                rw.next()?.name
            }
        } catch (_: Exception) {
            null
        }
    }

    override suspend fun branchDescription(branch: String): String? = withIoLock {
        repo.config.getString("branch", branch, "description")
    }

    override suspend fun setBranchDescription(branch: String, text: String) = withIoLock {
        repo.config.setString("branch", branch, "description", text)
        repo.config.save()
    }

    override suspend fun createBranch(name: String, atRevision: String) = withIoLock {
        val oid = repo.resolve(atRevision) ?: throw IllegalStateException("Revision „$atRevision“ fehlt.")
        val upd = repo.updateRef("refs/heads/$name")
        upd.setNewObjectId(oid)
        upd.update()
        Unit
    }

    override suspend fun renameBranch(name: String, newName: String) = withIoLock {
        Git(repo).branchRename().setOldName(name).setNewName(newName).call()
        Unit
    }

    override suspend fun switchBranch(branch: String) = withIoLock {
        Git(repo).checkout().setName(branch).call()
        Unit
    }

    override suspend fun fastForward(commit: String) = withIoLock {
        val targetOid = ObjectId.fromString(commit)
        RevWalk(repo).use { rw ->
            val targetCommit = rw.parseCommit(targetOid)
            val headOid = repo.resolve(Constants.HEAD)
            val headTree = headOid?.let { rw.parseCommit(it).tree }
            val dco = DirCacheCheckout(repo, headTree, repo.lockDirCache(), targetCommit.tree)
            dco.setFailOnConflict(false)
            dco.checkout()
        }
        val head = repo.exactRef(Constants.HEAD)
        val refName = if (head != null && head.isSymbolic) head.target.name else Constants.HEAD
        val upd = repo.updateRef(refName)
        upd.setNewObjectId(targetOid)
        upd.update()
        Unit
    }

    override suspend fun tags(underPrefix: String): List<GitTag> = withIoLock {
        val fullPrefix = "refs/tags/$underPrefix"
        val refs = repo.refDatabase.getRefsByPrefix(fullPrefix)
        val out = mutableListOf<GitTag>()
        RevWalk(repo).use { rw ->
            for (ref in refs) {
                val oid = ref.objectId ?: continue
                val obj = rw.parseAny(oid)
                val shortName = ref.name.removePrefix("refs/tags/")
                when (obj) {
                    is org.eclipse.jgit.revwalk.RevTag -> {
                        val peeled = rw.peel(obj)
                        val commitOid = peeled.id.name
                        val date = obj.taggerIdent?.`when`?.toInstant()
                            ?: (peeled as? RevCommit)?.authorIdent?.`when`?.toInstant()
                            ?: Instant.EPOCH
                        val cleanMsg = stripSignatureFromTagMessage(obj.fullMessage)
                        out.add(GitTag(shortName, commitOid, date, cleanMsg))
                    }
                    is RevCommit -> {
                        val date = obj.authorIdent?.`when`?.toInstant() ?: Instant.ofEpochSecond(obj.commitTime.toLong())
                        out.add(GitTag(shortName, obj.name, date, ""))
                    }
                }
            }
        }
        out.sortedByDescending { it.date }
    }

    override suspend fun createTag(name: String, atRevision: String, message: String, fallbackName: String) = withIoLock {
        val targetOid = repo.resolve("$atRevision^{commit}")
            ?: throw IllegalStateException("Revision „$atRevision“ fehlt.")
        val ident = personIdent(fallbackName)
        val normalizedMsg = if (message.endsWith("\n")) message else "$message\n"
        val tb = TagBuilder().apply {
            setObjectId(targetOid, Constants.OBJ_COMMIT)
            tag = name
            tagger = ident
            this.message = normalizedMsg
        }
        val signer = signerProvider()
        if (signer != null) {
            val payload = tb.build()
            val sig = signer.sign(payload, SshSignature.GIT_NAMESPACE)
            tb.message = normalizedMsg + sig
        }
        val tagOid = repo.newObjectInserter().use { inserter ->
            val id = inserter.insert(tb)
            inserter.flush()
            id
        }
        val upd = repo.updateRef("refs/tags/$name")
        upd.setNewObjectId(tagOid)
        upd.isForceUpdate = true
        upd.update()
        Unit
    }

    override suspend fun notes(inRef: String): Map<String, String> = withIoLock {
        val map = loadNoteMap(inRef) ?: return@withIoLock emptyMap()
        val out = LinkedHashMap<String, String>()
        repo.newObjectReader().use { reader ->
            for (note in map) {
                try {
                    out[note.name] = reader.open(note.data).bytes.toString(Charsets.UTF_8)
                } catch (_: Exception) {
                }
            }
        }
        out
    }

    override suspend fun setNote(text: String, onCommit: String, inRef: String, fallbackName: String) = withIoLock {
        val existing = loadNoteMap(inRef) ?: NoteMap.newEmptyMap()
        val commitOid = ObjectId.fromString(onCommit)
        val ident = personIdent(fallbackName)
        val prevTip = repo.resolve(inRef)
        repo.newObjectInserter().use { inserter ->
            val blob = inserter.insert(Constants.OBJ_BLOB, text.toByteArray(Charsets.UTF_8))
            existing.set(commitOid, blob)
            val treeId = existing.writeTree(inserter)
            val cb = CommitBuilder().apply {
                setTreeId(treeId)
                if (prevTip != null) setParentId(prevTip)
                author = ident
                committer = ident
                message = "Notes updated by Zadur\n"
            }
            val newTip = inserter.insert(cb)
            inserter.flush()
            val upd = repo.updateRef(inRef)
            upd.setNewObjectId(newTip)
            upd.isForceUpdate = true
            upd.update()
        }
        Unit
    }

    override suspend fun mergeNotes(otherRef: String, intoRef: String, fallbackName: String) = withIoLock {
        val oursOid = repo.resolve(intoRef) ?: return@withIoLock
        val theirsOid = repo.resolve(otherRef) ?: return@withIoLock
        if (oursOid == theirsOid) return@withIoLock

        val oursNotes = loadNotesStrings(intoRef)
        val theirsNotes = loadNotesStrings(otherRef)
        val allCommits = (oursNotes.keys + theirsNotes.keys).toSortedSet()

        val mergedMap = NoteMap.newEmptyMap()
        val ident = personIdent(fallbackName)
        repo.newObjectInserter().use { inserter ->
            for (commitHex in allCommits) {
                val lines = LinkedHashSet<String>()
                oursNotes[commitHex]?.lineSequence()?.filter { it.isNotEmpty() }?.forEach { lines.add(it) }
                theirsNotes[commitHex]?.lineSequence()?.filter { it.isNotEmpty() }?.forEach { lines.add(it) }
                val sortedContent = lines.sorted().joinToString("\n") + "\n"
                val blob = inserter.insert(Constants.OBJ_BLOB, sortedContent.toByteArray(Charsets.UTF_8))
                mergedMap.set(ObjectId.fromString(commitHex), blob)
            }
            val treeId = mergedMap.writeTree(inserter)
            val cb = CommitBuilder().apply {
                setTreeId(treeId)
                setParentIds(oursOid, theirsOid)
                author = ident
                committer = ident
                message = "Merged notes by Zadur\n"
            }
            val newTip = inserter.insert(cb)
            inserter.flush()
            val upd = repo.updateRef(intoRef)
            upd.setNewObjectId(newTip)
            upd.isForceUpdate = true
            upd.update()
        }
        Unit
    }

    override suspend fun signatures(revisions: List<String>, knownKeys: List<SshPublicKey>): Map<String, SignatureInfo> =
        withIoLock {
            val out = LinkedHashMap<String, SignatureInfo>()
            repo.newObjectReader().use { reader ->
                RevWalk(repo).use { rw ->
                    for (rev in revisions) {
                        val oid = try { repo.resolve("$rev^{commit}") } catch (_: Exception) { null } ?: continue
                        try {
                            val raw = reader.open(oid, Constants.OBJ_COMMIT).bytes
                            val parsed = extractCommitSignature(raw)
                            if (parsed == null) {
                                out[rev] = SignatureInfo.UNSIGNED
                            } else {
                                val rc = rw.parseCommit(oid)
                                val date = rc.authorIdent?.`when`?.toInstant() ?: Instant.ofEpochSecond(rc.commitTime.toLong())
                                out[rev] = SignatureInfo.verify(parsed.first, parsed.second, knownKeys, date)
                            }
                        } catch (_: Exception) {
                            out[rev] = SignatureInfo.UNSIGNED
                        }
                    }
                }
            }
            out
        }

    // ---- High-level book & sync operations ----

    suspend fun changedPaths(): List<String> = withIoLock {
        val status = Git(repo).status().call()
        val raw = status.added + status.changed + status.removed +
            status.missing + status.modified + status.untracked
        raw.filterNot { it == SceneFile.DEVICE_FOLDER || it.startsWith("${SceneFile.DEVICE_FOLDER}/") || it.endsWith("/.DS_Store") || it == ".DS_Store" }
            .sorted()
    }

    /** Stages all non-ignored files and commits (optionally signed with Ed25519 SSHSIG). */
    suspend fun stageAndCommit(message: String, fallbackName: String, extraParents: List<String> = emptyList()): String =
        withIoLock {
            val git = Git(repo)
            git.add().addFilepattern(".").call()
            git.add().setUpdate(true).addFilepattern(".").call()

            val treeId = buildWorkingTreeOid()
            // Also sync index with the exact tree so `git status` is completely clean
            val dc = repo.lockDirCache()
            try {
                dc.clear()
                val builder = dc.builder()
                TreeWalk(repo).use { tw ->
                    tw.addTree(treeId)
                    tw.isRecursive = true
                    while (tw.next()) {
                        if (!tw.isSubtree) {
                            val f = File(bookDir, tw.pathString)
                            val entry = DirCacheEntry(tw.pathString).apply {
                                fileMode = tw.getFileMode(0)
                                setObjectId(tw.getObjectId(0))
                                if (f.isFile) {
                                    setLength(f.length())
                                    setLastModified(Instant.ofEpochMilli(f.lastModified()))
                                }
                            }
                            builder.add(entry)
                        }
                    }
                }
                builder.commit()
            } finally {
                dc.unlock()
            }

            val headOid = repo.resolve(Constants.HEAD)
            val parents = buildList {
                if (headOid != null) add(headOid)
                for (p in extraParents) add(ObjectId.fromString(p))
            }
            val ident = personIdent(fallbackName)
            val cb = CommitBuilder().apply {
                setTreeId(treeId)
                setParentIds(parents)
                author = ident
                committer = ident
                this.message = message
            }
            val signer = signerProvider()
            if (signer != null) {
                val payload = cb.build()
                val armored = signer.sign(payload, SshSignature.GIT_NAMESPACE)
                cb.gpgSignature = GpgSignature(armored.toByteArray(Charsets.UTF_8))
            }
            val commitOid = repo.newObjectInserter().use { inserter ->
                val oid = inserter.insert(cb)
                inserter.flush()
                oid
            }
            val headRef = repo.exactRef(Constants.HEAD)
            val targetRef = if (headRef != null && headRef.isSymbolic) headRef.target.name else "refs/heads/main"
            val upd = repo.updateRef(targetRef)
            upd.setNewObjectId(commitOid)
            upd.update()
            commitOid.name
        }

    suspend fun remoteUrl(remote: String = "origin"): String? = withIoLock {
        repo.config.getString("remote", remote, "url")
    }

    suspend fun setRemoteUrl(url: String, remote: String = "origin") = withIoLock {
        repo.config.setString("remote", remote, "url", url)
        repo.config.setString("remote", remote, "fetch", "+refs/heads/*:refs/remotes/$remote/*")
        repo.config.save()
    }

    suspend fun removeRemote(remote: String = "origin") = withIoLock {
        repo.config.unsetSection("remote", remote)
        repo.config.save()
    }

    suspend fun fetch(remote: String = "origin", login: HttpLogin? = null): Unit = withIoLock {
        val url = repo.config.getString("remote", remote, "url")
            ?: throw IllegalStateException("Kein Server verbunden.")
        val refSpecs = listOf(
            RefSpec("+refs/heads/*:refs/remotes/$remote/*"),
            RefSpec("+refs/tags/*:refs/tags/*"),
            RefSpec("+refs/notes/commits:refs/notes/$remote/commits"),
            RefSpec("+refs/notes/crea-stamps:refs/notes/$remote/crea-stamps"),
            RefSpec("+refs/notes/stet-stamps:refs/notes/$remote/stet-stamps")
        )
        runWithHttpsGuard(url, login) { creds, callback ->
            Git(repo).fetch()
                .setRemote(remote)
                .setRefSpecs(refSpecs)
                .setRemoveDeletedRefs(false)
                .setTimeout(60)
                .setCredentialsProvider(creds)
                .setTransportConfigCallback(callback)
                .call()
            Unit
        }
    }

    suspend fun push(specs: List<String>, remote: String = "origin", login: HttpLogin? = null): Unit = withIoLock {
        if (specs.isEmpty()) return@withIoLock
        val url = repo.config.getString("remote", remote, "url")
            ?: throw IllegalStateException("Kein Server verbunden.")
        runWithHttpsGuard(url, login) { creds, callback ->
            Git(repo).push()
                .setRemote(remote)
                .setRefSpecs(specs.map { RefSpec(it) })
                .setTimeout(60)
                .setCredentialsProvider(creds)
                .setTransportConfigCallback(callback)
                .call()
            Unit
        }
    }

    suspend fun listRemoteRefs(url: String, login: HttpLogin? = null): Map<String, String> = withIoLock {
        runWithHttpsGuard(url, login) { creds, callback ->
            Git.lsRemoteRepository()
                .setRemote(url)
                .setTimeout(60)
                .setCredentialsProvider(creds)
                .setTransportConfigCallback(callback)
                .call()
                .associate { it.name to (it.objectId?.name.orEmpty()) }
        }
    }

    /** True 3-way merge completely in memory (never mutates working tree). */
    suspend fun inMemoryMerge(
        oursRev: String,
        theirsRev: String,
        oursLabel: String = "Dieses Gerät",
        theirsLabel: String = "Server"
    ): InMemoryMergeResult {
        val baseRev = mergeBase(oursRev, theirsRev)
        val baseTree = baseRev?.let { files(it) } ?: emptyMap()
        val oursTree = files(oursRev)
        val theirsTree = files(theirsRev)
        val allBlobIds = (baseTree.values + oursTree.values + theirsTree.values).toSet()
        val allBlobs = blobs(allBlobIds)

        fun bytes(tree: Map<String, String>, path: String): ByteArray? = tree[path]?.let { allBlobs[it] }

        val mergedFiles = LinkedHashMap<String, ByteArray>()
        val deletedPaths = LinkedHashSet<String>()
        val conflicts = mutableListOf<MergeConflict>()
        val oursRaw = LinkedHashMap<String, ByteArray>()
        val theirsRaw = LinkedHashMap<String, ByteArray>()

        val baseManifest = bytes(baseTree, Manifest.FILE_NAME)?.let { runCatching { Manifest.parse(it.toString(Charsets.UTF_8)) }.getOrNull() }
        val oursManifest = bytes(oursTree, Manifest.FILE_NAME)?.let { runCatching { Manifest.parse(it.toString(Charsets.UTF_8)) }.getOrNull() }
        val theirsManifest = bytes(theirsTree, Manifest.FILE_NAME)?.let { runCatching { Manifest.parse(it.toString(Charsets.UTF_8)) }.getOrNull() }
        val mergedManifest = if (oursManifest != null && theirsManifest != null) {
            ManifestMerger.merge(baseManifest, oursManifest, theirsManifest)
        } else {
            oursManifest ?: theirsManifest
        }

        val allPaths = (baseTree.keys + oursTree.keys + theirsTree.keys).toSortedSet()
        for (path in allPaths) {
            val bId = baseTree[path]
            val oId = oursTree[path]
            val tId = theirsTree[path]
            bytes(oursTree, path)?.let { oursRaw[path] = it }
            bytes(theirsTree, path)?.let { theirsRaw[path] = it }

            if (path == Manifest.FILE_NAME && mergedManifest != null) {
                mergedFiles[path] = mergedManifest.yaml().toByteArray(Charsets.UTF_8)
                continue
            }

            if (oId == tId) {
                if (oId != null) mergedFiles[path] = allBlobs[oId]!! else deletedPaths.add(path)
                continue
            }
            if (oId == bId) {
                if (tId != null) mergedFiles[path] = allBlobs[tId]!! else deletedPaths.add(path)
                continue
            }
            if (tId == bId) {
                if (oId != null) mergedFiles[path] = allBlobs[oId]!! else deletedPaths.add(path)
                continue
            }

            // Both sides changed
            if (oId == null && tId != null) {
                conflicts.add(MergeConflict(path, MergeConflict.Kind.DeletedInMain))
                continue
            }
            if (oId != null && tId == null) {
                conflicts.add(MergeConflict(path, MergeConflict.Kind.DeletedInExperiment))
                continue
            }

            val bBytes = bId?.let { allBlobs[it] }
            val oBytes = allBlobs[oId!!]!!
            val tBytes = allBlobs[tId!!]!!

            if (path.startsWith("${SceneFile.FOLDER}/") && path.endsWith(".md")) {
                val sceneId = path.removePrefix("${SceneFile.FOLDER}/").removeSuffix(".md")
                val bScene = bBytes?.let { SceneFile.parse(sceneId, it.toString(Charsets.UTF_8)) }
                val oScene = SceneFile.parse(sceneId, oBytes.toString(Charsets.UTF_8))
                val tScene = SceneFile.parse(sceneId, tBytes.toString(Charsets.UTF_8))
                val parts = SceneFile.mergingParts(bScene, oScene, tScene)
                if (!parts.bothChangedProse) {
                    mergedFiles[path] = parts.scene.serialized().toByteArray(Charsets.UTF_8)
                } else {
                    val (mergedText, hasConflict) = mergeTextThreeWay(
                        bScene?.body.orEmpty(),
                        oScene.body,
                        tScene.body,
                        oursLabel,
                        theirsLabel
                    )
                    if (!hasConflict) {
                        mergedFiles[path] = parts.scene.withBody(mergedText).serialized().toByteArray(Charsets.UTF_8)
                    } else {
                        val segments = ConflictSegment.parse(mergedText)
                        if (segments != null) {
                            mergedFiles[path] = parts.scene.serialized().toByteArray(Charsets.UTF_8)
                            conflicts.add(MergeConflict(path, MergeConflict.Kind.Text(segments)))
                        } else {
                            conflicts.add(MergeConflict(path, MergeConflict.Kind.Whole))
                        }
                    }
                }
                continue
            }

            if (isTextPath(path)) {
                val (mergedText, hasConflict) = mergeTextThreeWay(
                    bBytes?.toString(Charsets.UTF_8).orEmpty(),
                    oBytes.toString(Charsets.UTF_8),
                    tBytes.toString(Charsets.UTF_8),
                    oursLabel,
                    theirsLabel
                )
                if (!hasConflict) {
                    mergedFiles[path] = mergedText.toByteArray(Charsets.UTF_8)
                } else {
                    val segments = ConflictSegment.parse(mergedText)
                    if (segments != null) {
                        conflicts.add(MergeConflict(path, MergeConflict.Kind.Text(segments)))
                    } else {
                        conflicts.add(MergeConflict(path, MergeConflict.Kind.Whole))
                    }
                }
            } else {
                conflicts.add(MergeConflict(path, MergeConflict.Kind.Whole))
            }
        }

        return InMemoryMergeResult(
            oursRev = oursRev,
            theirsRev = theirsRev,
            baseRev = baseRev,
            mergedFiles = mergedFiles,
            deletedPaths = deletedPaths,
            conflicts = conflicts,
            oursFiles = oursRaw,
            theirsFiles = theirsRaw,
            mergedManifest = mergedManifest,
            oursManifest = oursManifest,
            theirsManifest = theirsManifest
        )
    }

    /** Writes a resolved merge result to disk and creates a 2-parent merge commit. */
    suspend fun applyResolvedMerge(
        merge: InMemoryMergeResult,
        decisions: MergeDecisions,
        commitMessageBuilder: (totalWords: Int) -> String,
        fallbackName: String
    ): String {
        val finalFiles = LinkedHashMap(merge.mergedFiles)
        val finalDeleted = LinkedHashSet(merge.deletedPaths)
        var manifest = merge.mergedManifest

        for (conflict in merge.conflicts) {
            val res = decisions.resolution(conflict)
                ?: throw ExperimentException("Es sind noch nicht alle Stellen geklärt.")
            val path = conflict.path
            when (res) {
                is ConflictResolution.Text -> {
                    val sid = conflict.sceneId
                    if (sid != null) {
                        val headerBase = finalFiles[path]?.toString(Charsets.UTF_8)
                            ?.let { SceneFile.parse(sid, it) } ?: SceneFile(sid)
                        finalFiles[path] = headerBase.withBody(res.text).serialized().toByteArray(Charsets.UTF_8)
                    } else {
                        finalFiles[path] = res.text.toByteArray(Charsets.UTF_8)
                    }
                    finalDeleted.remove(path)
                }
                ConflictResolution.Keep -> {
                    val keepBytes = when (conflict.kind) {
                        MergeConflict.Kind.DeletedInMain -> merge.theirsFiles[path]
                        MergeConflict.Kind.DeletedInExperiment -> merge.oursFiles[path]
                        else -> merge.oursFiles[path] ?: merge.theirsFiles[path]
                    }
                    if (keepBytes != null) {
                        finalFiles[path] = keepBytes
                        finalDeleted.remove(path)
                    }
                    conflict.sceneId?.let { sid ->
                        manifest = manifest?.putBack(sid, merge.oursManifest, merge.theirsManifest)
                    }
                }
                ConflictResolution.Delete -> {
                    finalFiles.remove(path)
                    finalDeleted.add(path)
                    conflict.sceneId?.let { sid ->
                        manifest = manifest?.removeScene(sid)
                    }
                }
                ConflictResolution.Main -> {
                    merge.oursFiles[path]?.let { finalFiles[path] = it; finalDeleted.remove(path) }
                        ?: run { finalFiles.remove(path); finalDeleted.add(path) }
                }
                ConflictResolution.Experiment -> {
                    merge.theirsFiles[path]?.let { finalFiles[path] = it; finalDeleted.remove(path) }
                        ?: run { finalFiles.remove(path); finalDeleted.add(path) }
                }
            }
        }

        if (manifest != null) {
            finalFiles[Manifest.FILE_NAME] = manifest.yaml().toByteArray(Charsets.UTF_8)
        }

        withIoLock {
            for (rel in finalDeleted) {
                File(bookDir, rel).delete()
            }
            for ((rel, bytes) in finalFiles) {
                val target = File(bookDir, rel)
                target.parentFile?.mkdirs()
                target.writeBytes(bytes)
            }
        }

        val totalWords = manifest?.sceneIds?.sumOf { sid ->
            val bytes = finalFiles["${SceneFile.FOLDER}/$sid.md"] ?: return@sumOf 0
            de.zadur.core.model.TextStats.words(SceneFile.parse(sid, bytes.toString(Charsets.UTF_8)).body)
        } ?: 0

        val theirsOid = resolve(merge.theirsRev) ?: merge.theirsRev
        return stageAndCommit(commitMessageBuilder(totalWords), fallbackName, extraParents = listOf(theirsOid))
    }

    /** Connectivity integrity check across all branches, tags, notes, and snapshots. */
    suspend fun integrityProblem(): String? = withIoLock {
        try {
            repo.newObjectReader().use { reader ->
                RevWalk(repo).use { rw ->
                    val refs = repo.refDatabase.getRefsByPrefix("refs/")
                    val visitedCommits = HashSet<ObjectId>()
                    for (ref in refs) {
                        val oid = ref.objectId ?: continue
                        val obj = rw.parseAny(oid)
                        val commit = rw.peel(obj) as? RevCommit ?: continue
                        rw.markStart(commit)
                    }
                    for (c in rw) {
                        if (!visitedCommits.add(c.id)) continue
                        TreeWalk(repo).use { tw ->
                            tw.addTree(c.tree)
                            tw.isRecursive = true
                            while (tw.next()) {
                                if (!tw.isSubtree && !reader.has(tw.getObjectId(0))) {
                                    return@withIoLock "Fehlende Datei ${tw.pathString} in ${c.name.take(7)}"
                                }
                            }
                        }
                    }
                }
            }
            null
        } catch (e: Exception) {
            e.message ?: "Verlauf beschädigt"
        }
    }

    // ---- Internal helpers ----

    private fun loadNoteMap(refName: String): NoteMap? {
        val oid = try { repo.resolve(refName) } catch (_: Exception) { null } ?: return null
        return try {
            RevWalk(repo).use { rw ->
                NoteMap.read(repo.newObjectReader(), rw.parseCommit(oid))
            }
        } catch (_: Exception) {
            null
        }
    }

    private fun loadNotesStrings(refName: String): Map<String, String> {
        val map = loadNoteMap(refName) ?: return emptyMap()
        val out = LinkedHashMap<String, String>()
        repo.newObjectReader().use { reader ->
            for (n in map) {
                out[n.name] = reader.open(n.data).bytes.toString(Charsets.UTF_8)
            }
        }
        return out
    }

    private suspend fun <T> withIoLock(block: () -> T): T = mutex.withLock {
        withContext(Dispatchers.IO) { block() }
    }

    companion object {
        /**
         * Configures JGit for Android's sandbox where `user.home`, `/etc/gitconfig`, and external
         * `git` binaries do not exist or are unreadable.
         */
        fun configureRuntime(homeDir: File) {
            homeDir.mkdirs()
            runCatching { System.setProperty("user.home", homeDir.absolutePath) }
            val delegate = SystemReader.getInstance()
            val emptyConfigDir = File(homeDir, ".zadur-jgit").apply { mkdirs() }
            SystemReader.setInstance(object : SystemReader() {
                override fun getHostname(): String = "android.local"
                override fun getenv(variable: String?): String? = delegate.getenv(variable)
                override fun getProperty(key: String?): String? =
                    if (key == "user.home") homeDir.absolutePath else delegate.getProperty(key)
                override fun openUserConfig(parent: org.eclipse.jgit.lib.Config?, fs: FS?): FileBasedConfig =
                    FileBasedConfig(parent, File(emptyConfigDir, "user.gitconfig"), fs ?: FS.DETECTED)
                override fun openSystemConfig(parent: org.eclipse.jgit.lib.Config?, fs: FS?): FileBasedConfig =
                    FileBasedConfig(parent, File(emptyConfigDir, "system.gitconfig"), fs ?: FS.DETECTED)
                override fun openJGitConfig(parent: org.eclipse.jgit.lib.Config?, fs: FS?): FileBasedConfig =
                    FileBasedConfig(parent, File(emptyConfigDir, "jgit.config"), fs ?: FS.DETECTED)
                override fun getCurrentTime(): Long = System.currentTimeMillis()
                override fun getTimezone(`when`: Long): Int = TimeZone.getDefault().getOffset(`when`) / (60 * 1000)
            })
        }

        fun init(bookDir: File): JGitEngine {
            bookDir.mkdirs()
            val git = Git.init().setDirectory(bookDir).setInitialBranch("main").call()
            return JGitEngine(bookDir, git.repository)
        }

        fun open(bookDir: File): JGitEngine {
            RepositoryGuard.sanitize(bookDir)
            val repo = FileRepositoryBuilder()
                .setGitDir(File(bookDir, ".git"))
                .setWorkTree(bookDir)
                .setMustExist(true)
                .build()
            return JGitEngine(bookDir, repo)
        }

        suspend fun clone(
            remoteUrl: String,
            targetDir: File,
            login: HttpLogin? = null
        ): JGitEngine = withContext(Dispatchers.IO) {
            targetDir.parentFile?.mkdirs()
            runWithHttpsGuard(remoteUrl, login) { creds, callback ->
                val git = Git.cloneRepository()
                    .setURI(remoteUrl)
                    .setDirectory(targetDir)
                    .setCloneAllBranches(true)
                    .setTimeout(60)
                    .setCredentialsProvider(creds)
                    .setTransportConfigCallback(callback)
                    .call()
                RepositoryGuard.sanitize(targetDir)
                JGitEngine(targetDir, git.repository)
            }
        }

        fun serverKey(url: String): String? = try {
            val uri = URI(url.trim())
            val host = uri.host ?: return null
            val port = uri.port
            val isDefault = port <= 0 ||
                (uri.scheme.equals("https", true) && port == 443) ||
                (uri.scheme.equals("http", true) && port == 80)
            if (isDefault) host.lowercase() else "${host.lowercase()}:$port"
        } catch (_: Exception) {
            null
        }

        fun isSecureUrl(url: String): Boolean = url.trim().lowercase().startsWith("https://")

        internal fun mergeTextThreeWay(
            base: String,
            ours: String,
            theirs: String,
            oursLabel: String,
            theirsLabel: String
        ): Pair<String, Boolean> {
            val result = MergeAlgorithm().merge(
                RawTextComparator.DEFAULT,
                RawText(base.toByteArray(Charsets.UTF_8)),
                RawText(ours.toByteArray(Charsets.UTF_8)),
                RawText(theirs.toByteArray(Charsets.UTF_8))
            )
            val out = ByteArrayOutputStream()
            MergeFormatter().formatMerge(out, result, "Basis", oursLabel, theirsLabel, Charsets.UTF_8)
            return out.toString(Charsets.UTF_8.name()) to result.containsConflicts()
        }

        private fun isTextPath(path: String): Boolean {
            val lower = path.lowercase()
            return lower.endsWith(".md") || lower.endsWith(".yaml") || lower.endsWith(".yml") ||
                lower.endsWith(".txt") || lower.endsWith(".css") || lower.endsWith(".pub") ||
                lower.endsWith(".gitignore") || lower.endsWith(".json")
        }

        internal fun extractCommitSignature(raw: ByteArray): Pair<String, ByteArray>? {
            val text = raw.toString(Charsets.UTF_8)
            val headerEnd = text.indexOf("\n\n").let { if (it < 0) text.length else it }
            val header = text.substring(0, headerEnd)
            val body = text.substring(headerEnd)
            val lines = header.split('\n')

            val sigLines = mutableListOf<String>()
            val unsignedLines = mutableListOf<String>()
            var inSig = false
            for (line in lines) {
                if (!inSig && line.startsWith("gpgsig ")) {
                    inSig = true
                    sigLines.add(line.removePrefix("gpgsig "))
                } else if (inSig && line.startsWith(" ")) {
                    sigLines.add(line.substring(1))
                } else {
                    inSig = false
                    unsignedLines.add(line)
                }
            }
            if (sigLines.isEmpty()) return null
            val armored = sigLines.joinToString("\n") + "\n"
            val payload = (unsignedLines.joinToString("\n") + body).toByteArray(Charsets.UTF_8)
            return armored to payload
        }

        private fun stripSignatureFromTagMessage(raw: String): String {
            val idx = raw.indexOf(SshSignature.BEGIN)
            val trimmed = if (idx >= 0) raw.substring(0, idx) else raw
            val pgpIdx = trimmed.indexOf("-----BEGIN PGP SIGNATURE-----")
            val finalStr = if (pgpIdx >= 0) trimmed.substring(0, pgpIdx) else trimmed
            return finalStr.trim()
        }

        private fun <T> runWithHttpsGuard(
            url: String,
            login: HttpLogin?,
            block: (CredentialsProvider?, org.eclipse.jgit.api.TransportConfigCallback) -> T
        ): T {
            val pendingCertError = arrayOfNulls<UntrustedCertificateException>(1)
            val server = serverKey(url) ?: url
            val host = try { URI(url.trim()).host ?: server } catch (_: Exception) { server }
            val creds = login?.let { UsernamePasswordCredentialsProvider(it.username, it.password) }

            val callback = org.eclipse.jgit.api.TransportConfigCallback { transport ->
                if (transport is TransportHttp) {
                    transport.httpConnectionFactory = TofuHttpConnectionFactory(server, host, pendingCertError)
                }
            }

            return try {
                block(creds, callback)
            } catch (e: Exception) {
                pendingCertError[0]?.let { throw it }
                val msg = collectMessages(e).lowercase()
                if ("not authorized" in msg || "authentication" in msg || "401" in msg || "403" in msg || "credentials" in msg) {
                    throw HttpAuthRequiredException(server)
                }
                throw e
            }
        }

        private fun collectMessages(t: Throwable?): String {
            val sb = StringBuilder()
            var cur = t
            while (cur != null) {
                cur.message?.let { sb.append(it).append(' ') }
                cur = cur.cause
            }
            return sb.toString()
        }
    }
}

/** Custom JGit HTTP factory enforcing 10s/60s timeouts and Zadur's TOFU TLS verification. */
private class TofuHttpConnectionFactory(
    private val server: String,
    private val host: String,
    private val errorSlot: Array<UntrustedCertificateException?>
) : JDKHttpConnectionFactory() {

    private val defaultTm: X509TrustManager by lazy {
        val tmf = TrustManagerFactory.getInstance(TrustManagerFactory.getDefaultAlgorithm())
        tmf.init(null as KeyStore?)
        tmf.trustManagers.filterIsInstance<X509TrustManager>().first()
    }

    private val trustManager: X509TrustManager by lazy {
        object : X509TrustManager {
            override fun checkClientTrusted(chain: Array<X509Certificate>, authType: String) =
                defaultTm.checkClientTrusted(chain, authType)

            override fun checkServerTrusted(chain: Array<X509Certificate>, authType: String) {
                val leaf = chain.firstOrNull() ?: throw CertificateException("Leere Zertifikatskette")
                val parsed = ServerCertificate.fromX509(leaf)
                val systemTrusted = try {
                    defaultTm.checkServerTrusted(chain, authType)
                    parsed.isFor(host)
                } catch (_: Exception) {
                    false
                }
                if (systemTrusted) {
                    ServerCertificates.trustedByDevice(server)
                    return
                }
                when (val answer = ServerCertificates.check(parsed, server)) {
                    ServerCertificates.Answer.Fine -> return
                    ServerCertificates.Answer.Unknown -> {
                        errorSlot[0] = UntrustedCertificateException(server, host, parsed, previous = null, isChange = false)
                        throw CertificateException("Untrusted certificate")
                    }
                    is ServerCertificates.Answer.Changed -> {
                        errorSlot[0] = UntrustedCertificateException(server, host, parsed, previous = answer.from, isChange = true)
                        throw CertificateException("Changed certificate")
                    }
                }
            }

            override fun getAcceptedIssuers(): Array<X509Certificate> = defaultTm.acceptedIssuers
        }
    }

    override fun create(url: URL): HttpConnection = configure(super.create(url))
    override fun create(url: URL, proxy: Proxy): HttpConnection = configure(super.create(url, proxy))

    private fun configure(conn: HttpConnection): HttpConnection {
        conn.setConnectTimeout(10_000)
        conn.setReadTimeout(60_000)
        conn.setHostnameVerifier(HostnameVerifier { _, _ -> true })
        try {
            conn.configure(null, arrayOf(trustManager), SecureRandom())
        } catch (_: Exception) {
        }
        return conn
    }
}
