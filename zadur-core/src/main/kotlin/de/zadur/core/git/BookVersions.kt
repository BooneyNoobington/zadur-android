package de.zadur.core.git

import de.zadur.core.crypto.BookStamps
import de.zadur.core.export.ExportFormat
import de.zadur.core.model.Manifest
import de.zadur.core.model.SceneFile
import de.zadur.core.model.Slug
import de.zadur.core.model.Snapshots
import de.zadur.core.model.TextStats
import de.zadur.core.model.WikiEntry
import de.zadur.core.model.WritingStats
import java.io.File
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale

data class SceneVersion(
    val commit: GitCommit,
    val path: String,
    val isSnapshot: Boolean
) {
    val id: String get() = commit.hash + if (isSnapshot) "-s" else ""
}

data class Experiment(
    val branch: String,
    val name: String,
    val isShelved: Boolean,
    val tip: String,
    val lastChange: Instant,
    val ahead: Int,
    val behind: Int,
    val isZadurBook: Boolean
) {
    val id: String get() = branch
    val isAdopted: Boolean get() = ahead == 0 && behind > 0
}

data class Milestone(
    val tag: String,
    val name: String,
    val note: String?,
    val commit: String,
    val date: Instant
) {
    val id: String get() = tag
    val isExport: Boolean get() = tag.startsWith(BookVersions.EXPORT_TAG_PREFIX)
}

data class ExperimentChanges(
    val scenes: List<SceneChange> = emptyList(),
    val structureChanged: Boolean = false,
    val otherFiles: List<String> = emptyList(),
    val mainChangedScenes: Int = 0
) {
    data class SceneChange(
        val id: String,
        val title: String,
        val kind: Kind,
        val wordsDelta: Int
    ) {
        enum class Kind { ADDED, EDITED, REMOVED }
    }

    val isEmpty: Boolean get() = scenes.isEmpty() && !structureChanged && otherFiles.isEmpty()
}

class ExperimentException(message: String) : Exception(message)

/** Shared version, snapshot, stats, experiment, milestone, and notes logic across Zadur apps. */
class BookVersions(val engine: GitEngine) {

    // ---- Snapshots ----

    suspend fun snapshot(device: String, fallbackName: String): String? {
        val head = engine.resolve("HEAD") ?: return null
        val ref = Snapshots.ref(device)
        val tree = engine.workingTree()
        if (tree == engine.resolve("HEAD^{tree}")) return null
        val previous = engine.resolve(ref)
        if (previous != null && tree == engine.resolve("$ref^{tree}")) return null

        val parent = if (previous != null && engine.isAncestor(head, previous)) previous else head
        val commit = engine.commit(tree, listOf(parent), Snapshots.message(device), fallbackName)
        engine.setReference(ref, commit)
        return commit
    }

    // ---- Scene history ----

    suspend fun history(sceneId: String, device: String? = null, limit: Int? = null): List<SceneVersion> {
        val path = "${SceneFile.FOLDER}/$sceneId.md"
        val versions = engine.log("HEAD", hiding = null, path = path, followRenames = true, limit = limit)
            .map { SceneVersion(it, it.path ?: path, isSnapshot = false) }
        if (device == null) return versions
        val ref = Snapshots.ref(device)
        if (engine.resolve(ref) == null) return versions
        val snapshots = engine.log(ref, hiding = "HEAD", path = path, followRenames = false, limit = limit)
            .map { SceneVersion(it, it.path ?: path, isSnapshot = true) }
        return newestFirst(snapshots, versions)
    }

    suspend fun version(sceneId: String, atRevision: String): SceneVersion? {
        val path = "${SceneFile.FOLDER}/$sceneId.md"
        val commit = engine.resolve("$atRevision^{commit}") ?: return null
        if (engine.show(path, commit) == null) return null
        val info = engine.log(listOf(commit), limit = 1).firstOrNull() ?: return null
        return SceneVersion(info, path, isSnapshot = false)
    }

    suspend fun text(version: SceneVersion): String? {
        val data = engine.show(version.path, version.commit.hash) ?: return null
        return SceneFile.parse("", data.toString(Charsets.UTF_8)).body
    }

    // ---- Writing stats ----

    suspend fun writingStats(
        wordCountsFile: File?,
        zone: ZoneId = ZoneId.systemDefault()
    ): WritingStats {
        val branches = engine.references("refs/heads/")
        val commits = engine.log(branches + "HEAD")
        if (commits.isEmpty()) return WritingStats.EMPTY
        val cache = WritingStats.loadWordCounts(wordCountsFile)
        val initialSize = cache.size
        val byHash = commits.associateBy { it.hash }

        suspend fun counted(hash: String): Int {
            cache[hash]?.let { return it }
            val w = try {
                wordsInTree(hash)
            } catch (_: Exception) {
                0
            }
            cache[hash] = w
            return w
        }

        suspend fun words(commit: GitCommit): Int =
            commit.trailers["Words"]?.toIntOrNull() ?: counted(commit.hash)

        val samples = mutableListOf<WritingStats.VersionSample>()
        for (commit in commits) {
            if (commit.parents.size > 1) continue
            val minutes = commit.trailers["Active-Minutes"]?.toIntOrNull() ?: 0
            val delta = commit.trailers["Words-Delta"]?.toIntOrNull() ?: run {
                val before = commit.parents.firstOrNull()?.let { p ->
                    byHash[p]?.let { words(it) } ?: counted(p)
                } ?: 0
                words(commit) - before
            }
            samples.add(WritingStats.VersionSample(commit.date, delta, minutes))
        }

        // First-parent line from HEAD
        val line = mutableListOf<GitCommit>()
        var next = engine.resolve("HEAD")
        val seen = HashSet<String>()
        while (next != null && seen.add(next)) {
            val c = byHash[next] ?: break
            line.add(c)
            next = c.parents.firstOrNull()
        }
        val progress = line.asReversed().map { c ->
            WritingStats.Point(c.hash, c.date, words(c))
        }.withIndex().sortedWith(compareBy({ it.value.date }, { it.index })).map { it.value }

        if (cache.size != initialSize) {
            WritingStats.saveWordCounts(cache, wordCountsFile)
        }
        return WritingStats(
            progress = progress,
            days = WritingStats.aggregateDays(samples.sortedBy { it.date }, zone)
        )
    }

    internal suspend fun wordsInTree(revision: String): Int {
        val files = engine.files(revision).filterKeys { it.lowercase().endsWith(".md") }
        fun dirOf(path: String): String = path.substringBeforeLast('/', "")
        val folder = if (files.keys.any { it.startsWith("${SceneFile.FOLDER}/") }) {
            SceneFile.FOLDER
        } else {
            val counts = files.keys.groupingBy(::dirOf).eachCount()
                .filterKeys { !it.startsWith(WikiEntry.FOLDER) && !it.startsWith(VersionMessage.FEEDBACK_FOLDER) }
            val candidates = if (counts.size > 1) counts.filterKeys { it.isNotEmpty() } else counts
            candidates.maxWithOrNull(compareBy<Map.Entry<String, Int>> { it.value }.thenByDescending { it.key })?.key ?: ""
        }
        val scenes = files.filterKeys { dirOf(it) == folder }
        val blobs = engine.blobs(scenes.values.toSet())
        return scenes.values.sumOf { oid ->
            val text = blobs[oid]?.toString(Charsets.UTF_8) ?: ""
            TextStats.words(SceneFile.parse("", text).body)
        }
    }

    // ---- Branches, experiments, milestones ----

    suspend fun mainBranch(): String {
        for (candidate in listOf("main", "master")) {
            if (engine.resolve("refs/heads/$candidate") != null) return candidate
        }
        return engine.currentBranch() ?: "main"
    }

    suspend fun currentBranch(): String = engine.currentBranch() ?: "main"

    suspend fun uniqueName(slug: String, namespaces: List<String>): String {
        var candidate = slug
        var counter = 2
        while (true) {
            val taken = namespaces.any { space -> engine.resolve("refs/$space$candidate") != null }
            if (!taken) return candidate
            candidate = "$slug-$counter"
            counter++
        }
    }

    suspend fun displayName(branch: String): String {
        if (branch == mainBranch()) return MAIN_VERSION_NAME
        val desc = engine.branchDescription(branch)?.trim()
        if (!desc.isNullOrEmpty()) return desc
        val short = when {
            branch.startsWith(EXPERIMENT_PREFIX) -> branch.removePrefix(EXPERIMENT_PREFIX)
            branch.startsWith(SHELVED_PREFIX) -> branch.removePrefix(SHELVED_PREFIX)
            else -> branch
        }
        return short.replace('-', ' ')
    }

    suspend fun isZadurBook(revision: String): Boolean =
        engine.show(Manifest.FILE_NAME, revision) != null

    suspend fun experiments(): List<Experiment> {
        val main = "refs/heads/${mainBranch()}"
        val result = mutableListOf<Experiment>()
        for (prefix in listOf(EXPERIMENT_PREFIX, SHELVED_PREFIX)) {
            for (ref in engine.references("refs/heads/$prefix")) {
                val tip = try {
                    engine.log(ref, limit = 1).firstOrNull()
                } catch (_: Exception) {
                    null
                } ?: continue
                val branch = ref.removePrefix("refs/heads/")
                val counts = engine.aheadBehind(ref, main)
                result.add(
                    Experiment(
                        branch = branch,
                        name = displayName(branch),
                        isShelved = prefix == SHELVED_PREFIX,
                        tip = tip.hash,
                        lastChange = tip.date,
                        ahead = counts?.ahead ?: 0,
                        behind = counts?.behind ?: 0,
                        isZadurBook = isZadurBook(ref)
                    )
                )
            }
        }
        return result.sortedWith(compareByDescending<Experiment> { it.lastChange }.thenBy { it.branch })
    }

    suspend fun startExperiment(name: String, carryChanges: Boolean, save: suspend () -> Unit): String {
        val trimmed = name.trim()
        if (trimmed.isEmpty()) throw ExperimentException("Das Experiment braucht einen Namen.")
        if (!carryChanges) save()
        val slug = uniqueName(Slug.make(trimmed), listOf("heads/$EXPERIMENT_PREFIX", "heads/$SHELVED_PREFIX"))
        val branch = EXPERIMENT_PREFIX + slug
        engine.createBranch(branch, "HEAD")
        engine.switchBranch(branch)
        engine.setBranchDescription(branch, trimmed)
        return branch
    }

    suspend fun switchTo(branch: String, save: suspend () -> Unit): Boolean {
        if (engine.resolve("refs/heads/$branch") == null) {
            throw ExperimentException("„$branch“ gibt es nicht.")
        }
        if (branch == currentBranch()) return false
        if (!isZadurBook("refs/heads/$branch")) {
            val dn = displayName(branch)
            throw ExperimentException("„$dn“ stammt aus der Zeit vor Zadur und kann nicht geöffnet werden. Übernehmen lässt es sich trotzdem.")
        }
        save()
        engine.switchBranch(branch)
        return true
    }

    suspend fun shelve(branch: String, save: suspend () -> Unit): Boolean {
        if (!branch.startsWith(EXPERIMENT_PREFIX)) return false
        var switched = false
        if (branch == currentBranch()) {
            switched = switchTo(mainBranch(), save)
        }
        val slug = branch.removePrefix(EXPERIMENT_PREFIX)
        val target = SHELVED_PREFIX + uniqueName(slug, listOf("heads/$SHELVED_PREFIX"))
        engine.renameBranch(branch, target)
        return switched
    }

    suspend fun unshelve(branch: String) {
        if (!branch.startsWith(SHELVED_PREFIX)) return
        val slug = branch.removePrefix(SHELVED_PREFIX)
        val target = EXPERIMENT_PREFIX + uniqueName(slug, listOf("heads/$EXPERIMENT_PREFIX"))
        engine.renameBranch(branch, target)
    }

    suspend fun changes(branch: String): ExperimentChanges {
        val main = "refs/heads/${mainBranch()}"
        val tip = "refs/heads/$branch"
        if (engine.resolve(tip) == null) throw ExperimentException("„$branch“ gibt es nicht.")
        val base = engine.mergeBase(main, tip) ?: throw ExperimentException("„$branch“ gibt es nicht.")
        val before = engine.files(base)
        val after = engine.files(tip)
        val inMain = engine.files(main)

        val folder = "${SceneFile.FOLDER}/"
        var structureChanged = false
        val otherFiles = mutableListOf<String>()
        val scenePaths = mutableListOf<String>()

        for (path in (before.keys + after.keys).toSortedSet()) {
            if (before[path] == after[path]) continue
            if (path == Manifest.FILE_NAME) {
                structureChanged = true
                continue
            }
            if (path.startsWith(folder) && path.endsWith(".md")) {
                scenePaths.add(path)
            } else {
                otherFiles.add(path)
            }
        }

        val blobIds = scenePaths.flatMap { listOfNotNull(before[it], after[it]) }.toSet()
        val blobs = engine.blobs(blobIds)
        val sceneChanges = scenePaths.map { path ->
            val id = path.removePrefix(folder).removeSuffix(".md")
            val old = before[path]?.let { blobs[it] }?.let { SceneFile.parse(id, it.toString(Charsets.UTF_8)) }
            val now = after[path]?.let { blobs[it] }?.let { SceneFile.parse(id, it.toString(Charsets.UTF_8)) }
            val kind = when {
                before[path] == null -> ExperimentChanges.SceneChange.Kind.ADDED
                after[path] == null -> ExperimentChanges.SceneChange.Kind.REMOVED
                else -> ExperimentChanges.SceneChange.Kind.EDITED
            }
            val delta = (now?.let { TextStats.words(it.body) } ?: 0) - (old?.let { TextStats.words(it.body) } ?: 0)
            ExperimentChanges.SceneChange(id, (now ?: old)?.displayTitle ?: id, kind, delta)
        }
        val mainChanged = (before.keys + inMain.keys).count { it.startsWith(folder) && before[it] != inMain[it] }
        return ExperimentChanges(sceneChanges, structureChanged, otherFiles, mainChanged)
    }

    data class ScenesToAdopt(
        val scenes: List<Pair<String, ByteArray>>,
        val structure: Manifest?,
        val subject: String,
        val trailers: List<String>
    )

    suspend fun scenesToAdopt(ids: List<String>, fromBranch: String): ScenesToAdopt {
        val ref = "refs/heads/$fromBranch"
        val structure = engine.show(Manifest.FILE_NAME, ref)?.let {
            try {
                Manifest.parse(it.toString(Charsets.UTF_8))
            } catch (_: Exception) {
                null
            }
        }
        val scenes = mutableListOf<Pair<String, ByteArray>>()
        val titles = mutableListOf<String>()
        for (id in ids) {
            val data = engine.show("${SceneFile.FOLDER}/$id.md", ref) ?: continue
            scenes.add(id to data)
            titles.add(SceneFile.parse(id, data.toString(Charsets.UTF_8)).displayTitle)
        }
        val name = displayName(fromBranch)
        val tip = engine.resolve(ref) ?: ""
        return ScenesToAdopt(
            scenes = scenes,
            structure = structure,
            subject = "Aus Experiment „$name“ übernommen: ${VersionMessage.list(titles)}",
            trailers = listOf("${GitCommit.TRAILER_PREFIX}Adopted-From: $fromBranch $tip")
        )
    }

    // ---- Milestones & export tags ----

    suspend fun milestones(): List<Milestone> {
        val tags = engine.tags(MILESTONE_PREFIX) + engine.tags(EXPORT_TAG_PREFIX)
        return tags.map { t ->
            Milestone(
                tag = t.name,
                name = t.subject,
                note = t.body.ifEmpty { null },
                commit = t.commit,
                date = t.date
            )
        }.sortedWith(compareByDescending<Milestone> { it.date }.thenBy { it.tag })
    }

    suspend fun markExport(
        format: ExportFormat,
        fileName: String,
        fallbackName: String,
        date: Instant = Instant.now()
    ): String {
        val day = DateTimeFormatter.ofPattern("yyyy-MM-dd", Locale.US)
            .withZone(ZoneId.systemDefault())
            .format(date)
        val slug = "$day-${format.tagName}"
        val name = EXPORT_TAG_PREFIX + uniqueName(slug, listOf("tags/$EXPORT_TAG_PREFIX"))
        engine.createTag(name, "HEAD", "Export: ${format.label}\n\nDatei: $fileName\n", fallbackName)
        return name
    }

    suspend fun setMilestone(
        name: String,
        note: String? = null,
        fallbackName: String,
        save: suspend () -> Unit
    ): Milestone? {
        val trimmed = name.trim()
        if (trimmed.isEmpty()) throw ExperimentException("Der Meilenstein braucht einen Namen.")
        save()
        val tag = MILESTONE_PREFIX + uniqueName(Slug.make(trimmed), listOf("tags/$MILESTONE_PREFIX"))
        val noteTrimmed = note?.trim()?.takeIf { it.isNotEmpty() }
        val message = if (noteTrimmed != null) "$trimmed\n\n$noteTrimmed\n" else "$trimmed\n"
        engine.createTag(tag, "HEAD", message, fallbackName)
        return milestones().firstOrNull { it.tag == tag }
    }

    // ---- Sync helpers ----

    sealed interface Relation {
        data object Same : Relation
        data class Ahead(val count: Int) : Relation
        data class Behind(val count: Int) : Relation
        data object Diverged : Relation
    }

    suspend fun relation(local: String, remote: String): Relation {
        val counts = engine.aheadBehind(local, remote) ?: return Relation.Same
        return when {
            counts.ahead == 0 && counts.behind == 0 -> Relation.Same
            counts.behind == 0 -> Relation.Ahead(counts.ahead)
            counts.ahead == 0 -> Relation.Behind(counts.behind)
            else -> Relation.Diverged
        }
    }

    suspend fun wentOnApart(branch: String): String =
        "„${displayName(branch)}“ wurde auf mehreren Geräten bearbeitet und wird erst einmal nicht abgeglichen."

    data class ExperimentSync(
        val updated: List<String> = emptyList(),
        val warnings: List<String> = emptyList(),
        val movedCurrent: Boolean = false
    )

    suspend fun integrateExperiments(
        remote: String,
        current: String,
        save: suspend () -> Unit
    ): ExperimentSync {
        val updated = mutableListOf<String>()
        val warnings = mutableListOf<String>()
        var movedCurrent = false
        val prefix = "refs/remotes/$remote/"
        val remoteRefs = engine.references(prefix + EXPERIMENT_PREFIX) + engine.references(prefix + SHELVED_PREFIX)
        for (remoteRef in remoteRefs) {
            val branch = remoteRef.removePrefix(prefix)
            val local = "refs/heads/$branch"
            val remoteTip = engine.resolve(remoteRef) ?: continue

            if (engine.resolve(local) == null) {
                if (branch.startsWith(EXPERIMENT_PREFIX)) {
                    val shelvedHere = "refs/heads/$SHELVED_PREFIX${branch.removePrefix(EXPERIMENT_PREFIX)}"
                    val shelvedTip = engine.resolve(shelvedHere)
                    if (shelvedTip != null && engine.isAncestor(remoteTip, shelvedTip)) continue
                }
                if (branch.startsWith(SHELVED_PREFIX)) {
                    val active = EXPERIMENT_PREFIX + branch.removePrefix(SHELVED_PREFIX)
                    if (engine.resolve("refs/heads/$active") == remoteTip && active != current) {
                        engine.renameBranch(active, branch)
                        continue
                    }
                }
                engine.createBranch(branch, remoteTip)
                updated.add(branch)
                continue
            }

            var state = relation(local, remoteRef)
            if (state is Relation.Behind && branch == current) {
                save()
                state = relation(local, remoteRef)
            }
            when (state) {
                is Relation.Behind -> {
                    if (branch == current) {
                        engine.fastForward(remoteTip)
                        movedCurrent = true
                    } else {
                        engine.setReference(local, remoteTip)
                    }
                    updated.add(branch)
                }
                Relation.Diverged -> warnings.add(wentOnApart(branch))
                Relation.Same, is Relation.Ahead -> Unit
            }
        }
        return ExperimentSync(updated, warnings, movedCurrent)
    }

    suspend fun pushSpecs(remote: String, device: String, notes: List<String> = emptyList()): List<String> {
        val specs = mutableListOf<String>()
        val branches = engine.references("refs/heads/")
        for (ref in branches) {
            val tracking = "refs/remotes/$remote/${ref.removePrefix("refs/heads/")}"
            if (engine.resolve(tracking) != null) {
                if (relation(ref, tracking) !is Relation.Ahead) continue
            }
            specs.add("$ref:$ref")
        }
        for (ref in branches) {
            if (!ref.startsWith("refs/heads/$SHELVED_PREFIX")) continue
            val active = EXPERIMENT_PREFIX + ref.removePrefix("refs/heads/$SHELVED_PREFIX")
            val remoteTip = engine.resolve("refs/remotes/$remote/$active")
            if (remoteTip != null && remoteTip == engine.resolve(ref) && engine.resolve("refs/heads/$active") == null) {
                specs.add(":refs/heads/$active")
            }
        }
        for (ref in notes) {
            val ours = engine.resolve(ref) ?: continue
            if (ours != engine.resolve(serverNotes(ref, remote))) {
                specs.add("$ref:$ref")
            }
        }
        val snap = Snapshots.ref(device)
        if (engine.resolve(snap) != null) {
            specs.add("+$snap:$snap")
        }
        return specs
    }

    suspend fun mergeNotes(remote: String, fallbackName: String) {
        for (ref in SYNCED_NOTES) {
            val server = serverNotes(ref, remote)
            val theirs = engine.resolve(server) ?: continue
            val ours = engine.resolve(ref)
            if (ours == null) {
                engine.setReference(ref, theirs)
                continue
            }
            if (ours == theirs) continue
            engine.mergeNotes(server, ref, fallbackName)
        }
    }

    companion object {
        const val EXPERIMENT_PREFIX = "experiments/"
        const val SHELVED_PREFIX = "shelved/"
        const val MILESTONE_PREFIX = "milestone/"
        const val EXPORT_TAG_PREFIX = "export/"
        const val MAIN_VERSION_NAME = "Hauptfassung"

        val SYNCED_NOTES = listOf("refs/notes/commits", BookStamps.NOTES_REF, BookStamps.LEGACY_NOTES_REF)

        fun serverNotes(ref: String, remote: String): String =
            "refs/notes/$remote/${ref.removePrefix("refs/notes/")}"

        internal fun newestFirst(snapshots: List<SceneVersion>, versions: List<SceneVersion>): List<SceneVersion> {
            val result = mutableListOf<SceneVersion>()
            var idx = 0
            for (snap in snapshots) {
                while (idx < versions.size && versions[idx].commit.date.isAfter(snap.commit.date)) {
                    result.add(versions[idx])
                    idx++
                }
                result.add(snap)
            }
            while (idx < versions.size) {
                result.add(versions[idx])
                idx++
            }
            return result
        }
    }
}
