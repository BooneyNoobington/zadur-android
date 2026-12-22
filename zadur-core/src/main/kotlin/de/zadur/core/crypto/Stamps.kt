package de.zadur.core.crypto

import de.zadur.core.git.GitEngine
import de.zadur.core.model.SceneFile
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import java.io.File
import java.net.URLDecoder
import java.net.URLEncoder
import java.security.cert.X509Certificate
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Base64
import java.util.Locale

data class Receipt(
    val commit: String,
    val text: String,
    val paths: List<String>
) {
    val data: ByteArray get() = text.toByteArray(Charsets.UTF_8)
    val digest: ByteArray get() = data.sha256()

    companion object {
        const val HEADER = "Crea-Receipt 1"
        const val LEGACY_HEADER = "Stet-Beleg 1"
    }
}

data class StampRecord(
    val kind: Kind,
    val commit: String,
    val authority: String,
    val time: Instant,
    val digest: ByteArray,
    val response: ByteArray,
    val fileName: String? = null
) {
    enum class Kind(val rawValue: String) {
        VERSION("version"),
        FILE("file");

        companion object {
            fun fromRaw(raw: String): Kind? = entries.firstOrNull { it.rawValue == raw }
        }
    }

    val id: String get() = "$commit-${kind.rawValue}-$authority-${digest.toHex()}-${time.epochSecond}"

    val line: String
        get() {
            val fields = mutableListOf(
                "crea-stamp",
                "1",
                kind.rawValue,
                encodeToken(authority),
                time.toString(),
                digest.toHex(),
                Base64.getEncoder().encodeToString(response)
            )
            fileName?.let { fields.add(encodeToken(it)) }
            return fields.joinToString(" ")
        }

    fun verify(anchors: List<X509Certificate>? = null): TimestampVerification? = try {
        val v = Rfc3161.verify(response, anchors)
        if (v.digest.contentEquals(digest)) v else null
    } catch (_: Exception) {
        null
    }

    override fun equals(other: Any?): Boolean =
        other is StampRecord && kind == other.kind && commit == other.commit && authority == other.authority &&
            time == other.time && digest.contentEquals(other.digest) && response.contentEquals(other.response) &&
            fileName == other.fileName

    override fun hashCode(): Int = id.hashCode()

    companion object {
        private fun encodeToken(s: String): String =
            URLEncoder.encode(s, "UTF-8").replace("+", "%20")

        private fun decodeToken(s: String): String = try {
            URLDecoder.decode(s, "UTF-8")
        } catch (_: Exception) {
            s
        }

        fun parseLine(line: String, commit: String): StampRecord? {
            val f = line.trim().split(' ').filter { it.isNotEmpty() }
            if (f.size < 7) return null
            if (f[0] != "crea-stamp" && f[0] != "stet-stamp") return null
            if (f[1] != "1") return null
            val kind = Kind.fromRaw(f[2]) ?: return null
            val time = try {
                Instant.parse(f[4])
            } catch (_: Exception) {
                return null
            }
            val digest = f[5].hexToBytes() ?: return null
            val response = try {
                Base64.getDecoder().decode(f[6])
            } catch (_: Exception) {
                return null
            }
            return StampRecord(
                kind = kind,
                commit = commit,
                authority = decodeToken(f[3]),
                time = time,
                digest = digest,
                response = response,
                fileName = if (f.size > 7) decodeToken(f[7]) else null
            )
        }
    }
}

@Serializable
data class PendingStamp(
    val kind: String,
    val commit: String,
    val digest: String,
    val fileName: String? = null,
    val createdEpochSec: Long,
    val done: List<String> = emptyList(),
    val failures: Map<String, Int> = emptyMap()
)

@Serializable
internal data class StampState(
    val lastDailyEpochSec: Long? = null,
    val pending: List<PendingStamp> = emptyList()
)

class BookStamps(
    val engine: GitEngine,
    val bookDir: File,
    val fallbackName: String
) {
    private val stateFile: File get() = File(File(bookDir, SceneFile.DEVICE_FOLDER), "zadur-stamps.json")
    private val legacyStateFile: File get() = File(File(bookDir, SceneFile.DEVICE_FOLDER), "stamps.json")
    private val json = Json { ignoreUnknownKeys = true }

    private suspend fun resolveCommit(revision: String): String =
        engine.resolve("$revision^{commit}") ?: throw IllegalStateException("Die Version „$revision“ gibt es nicht.")

    private suspend fun sortedEntries(commit: String): List<Pair<String, String>> =
        engine.files(commit)
            .filterKeys { '\n' !in it }
            .entries
            .map { it.key to it.value }
            .sortedWith { a, b -> compareUtf8Bytes(a.first, b.first) }

    private fun compareUtf8Bytes(a: String, b: String): Int {
        val ba = a.toByteArray(Charsets.UTF_8)
        val bb = b.toByteArray(Charsets.UTF_8)
        val min = minOf(ba.size, bb.size)
        for (i in 0 until min) {
            val cmp = (ba[i].toInt() and 0xFF) - (bb[i].toInt() and 0xFF)
            if (cmp != 0) return cmp
        }
        return ba.size - bb.size
    }

    suspend fun receipt(revision: String, header: String = Receipt.HEADER): Receipt {
        val commit = resolveCommit(revision)
        val entries = sortedEntries(commit)
        val checksums = HashMap<String, String>()
        val uniqueIds = entries.map { it.second }.distinct()
        val emptyHash = ByteArray(0).sha256().toHex()
        for (chunk in uniqueIds.chunked(BATCH_SIZE)) {
            for ((id, data) in engine.blobs(chunk)) {
                checksums[id] = data.sha256().toHex()
            }
        }
        val lines = mutableListOf(header, "Version $commit", "")
        for ((path, id) in entries) {
            lines.add("${checksums[id] ?: emptyHash}  $path")
        }
        return Receipt(commit, lines.joinToString("\n") + "\n", entries.map { it.first })
    }

    suspend fun writeFiles(commit: String, folder: File) {
        val entries = sortedEntries(commit)
        for (chunk in entries.chunked(BATCH_SIZE)) {
            val contents = engine.blobs(chunk.map { it.second }.distinct())
            for ((path, id) in chunk) {
                val parts = path.split('/')
                if (parts.any { it.isEmpty() || it == "." || it == ".." }) continue
                val target = parts.fold(folder) { acc, seg -> File(acc, seg) }
                target.parentFile?.mkdirs()
                target.writeBytes(contents[id] ?: ByteArray(0))
            }
        }
    }

    suspend fun all(): Map<String, List<StampRecord>> {
        val result = LinkedHashMap<String, MutableList<StampRecord>>()
        for (ref in listOf(NOTES_REF, LEGACY_NOTES_REF)) {
            for ((commit, text) in engine.notes(ref)) {
                for (line in text.lineSequence()) {
                    val rec = StampRecord.parseLine(line, commit) ?: continue
                    val list = result.getOrPut(commit) { mutableListOf() }
                    if (rec !in list) list.add(rec)
                }
            }
        }
        return result.mapValues { (_, v) -> v.sortedBy { it.time } }
    }

    suspend fun add(records: List<StampRecord>, commit: String) {
        val existing = engine.notes(NOTES_REF)[commit]?.lines()?.filter { it.isNotEmpty() }?.toMutableList() ?: mutableListOf()
        for (rec in records) {
            if (rec.line !in existing) existing.add(rec.line)
        }
        engine.setNote(existing.joinToString("\n") + "\n", commit, NOTES_REF, fallbackName)
    }

    suspend fun forFile(file: File): List<StampRecord> {
        val digest = file.readBytes().sha256()
        return all().values.flatten().filter { it.digest.contentEquals(digest) }.sortedBy { it.time }
    }

    internal fun loadState(): StampState {
        for (f in listOf(stateFile, legacyStateFile)) {
            if (f.isFile) {
                try {
                    return json.decodeFromString<StampState>(f.readText(Charsets.UTF_8))
                } catch (_: Exception) {
                }
            }
        }
        return StampState()
    }

    internal fun saveState(state: StampState) {
        try {
            stateFile.parentFile?.mkdirs()
            stateFile.writeText(json.encodeToString(state), Charsets.UTF_8)
            legacyStateFile.delete()
        } catch (_: Exception) {
        }
    }

    val pending: List<PendingStamp> get() = loadState().pending

    suspend fun queueVersion(revision: String = "HEAD", daily: Boolean = false, now: Instant = Instant.now()): Boolean {
        val today = now.atZone(ZoneId.systemDefault()).toLocalDate()
        fun isDoneToday(s: StampState): Boolean {
            if (!daily) return false
            val last = s.lastDailyEpochSec ?: return false
            return Instant.ofEpochSecond(last).atZone(ZoneId.systemDefault()).toLocalDate() == today
        }
        if (isDoneToday(loadState())) return false
        val rec = receipt(revision)
        var state = loadState()
        if (isDoneToday(state)) return false
        val list = state.pending.toMutableList()
        if (list.none { it.kind == StampRecord.Kind.VERSION.rawValue && it.commit == rec.commit }) {
            list.add(PendingStamp(StampRecord.Kind.VERSION.rawValue, rec.commit, rec.digest.toHex(), null, now.epochSecond))
        }
        state = state.copy(
            lastDailyEpochSec = if (daily) now.epochSecond else state.lastDailyEpochSec,
            pending = list
        )
        saveState(state)
        return true
    }

    suspend fun queueFile(file: File, revision: String = "HEAD", now: Instant = Instant.now()) {
        val digestHex = file.readBytes().sha256().toHex()
        val commit = resolveCommit(revision)
        val state = loadState()
        if (state.pending.none { it.digest == digestHex }) {
            saveState(
                state.copy(
                    pending = state.pending + PendingStamp(
                        kind = StampRecord.Kind.FILE.rawValue,
                        commit = commit,
                        digest = digestHex,
                        fileName = file.name,
                        createdEpochSec = now.epochSecond
                    )
                )
            )
        }
    }

    data class RunResult(val stamped: Int = 0, val problems: List<String> = emptyList(), val pending: Int = 0)

    suspend fun process(authorities: List<TimestampAuthority>, client: TimestampClient): RunResult {
        if (authorities.isEmpty()) return RunResult(pending = pending.size)
        var stamped = 0
        val problems = mutableListOf<String>()
        for (orig in pending) {
            var item = orig
            val digest = item.digest.hexToBytes() ?: continue
            val kind = StampRecord.Kind.fromRaw(item.kind) ?: continue
            val records = mutableListOf<Pair<StampRecord, String>>()
            val failures = item.failures.toMutableMap()

            for (auth in authorities) {
                if (auth.url in item.done || (failures[auth.url] ?: 0) >= MAX_ATTEMPTS) continue
                try {
                    val ts = client.stamp(digest, auth)
                    records.add(
                        StampRecord(kind, item.commit, auth.name, ts.time, digest, ts.response, item.fileName) to auth.url
                    )
                } catch (e: Exception) {
                    failures[auth.url] = (failures[auth.url] ?: 0) + 1
                    val msg = e.message ?: "Zeitstempel fehlgeschlagen"
                    if (msg !in problems) problems.add(msg)
                }
            }

            if (records.isNotEmpty()) {
                try {
                    add(records.map { it.first }, item.commit)
                    item = item.copy(done = item.done + records.map { it.second }, failures = failures)
                    stamped += records.size
                } catch (e: Exception) {
                    problems.add(e.message ?: "Notiz konnte nicht gespeichert werden")
                }
            } else {
                item = item.copy(failures = failures)
            }

            val current = loadState()
            val updated = current.pending.map {
                if (it.kind == item.kind && it.commit == item.commit && it.digest == item.digest) item else it
            }.filterNot { entry ->
                authorities.all { auth -> auth.url in entry.done || (entry.failures[auth.url] ?: 0) >= MAX_ATTEMPTS }
            }
            saveState(current.copy(pending = updated))
        }
        return RunResult(stamped, problems, pending.size)
    }

    suspend fun checkFile(file: File, anchors: List<X509Certificate>? = null): Pair<String, List<StampRecord>> {
        val found = forFile(file)
        val name = file.name
        val first = found.firstOrNull() ?: return (
            "Für „$name“ gibt es in diesem Buch keinen Zeitstempel. Schon ein einziges geändertes Zeichen ergibt eine andere Prüfsumme – oder die Datei stammt aus einem Export ohne Zeitstempel." to emptyList()
        )
        val unchecked = found.count { it.verify(anchors)?.trusted != true }
        val fmt = DateTimeFormatter.ofPattern("d. MMMM yyyy, HH:mm 'Uhr'", Locale.GERMAN).withZone(ZoneId.systemDefault())
        val sb = StringBuilder()
        sb.append("„$name“ ist genau die Datei, die am ${fmt.format(first.time)} gestempelt wurde")
        sb.append(
            when (val orig = first.fileName) {
                null, name -> "."
                else -> " (damals „$orig“)."
            }
        )
        sb.append("\n\n").append(formatRecords(found))
        if (unchecked > 0) {
            sb.append("\n\n$unchecked der Stempel ließen sich auf diesem Gerät nicht vollständig prüfen.")
        }
        return sb.toString() to found
    }

    companion object {
        const val NOTES_REF = "refs/notes/crea-stamps"
        const val LEGACY_NOTES_REF = "refs/notes/stet-stamps"
        private const val MAX_ATTEMPTS = 20
        private const val BATCH_SIZE = 64

        fun formatRecords(records: List<StampRecord>): String {
            val fmt = DateTimeFormatter.ofPattern("dd.MM.yyyy, HH:mm:ss", Locale.GERMAN).withZone(ZoneId.systemDefault())
            return records.joinToString("\n") { r ->
                "${r.authority}: ${fmt.format(r.time)}" + (r.fileName?.let { " – $it" } ?: "")
            }
        }
    }
}

object ProofSummary {
    fun text(signs: Boolean, timestampsOn: Boolean, isStamping: Boolean, pending: Int, last: Instant?): String {
        val parts = mutableListOf(if (signs) "Signiert" else "Nicht signiert")
        when {
            !timestampsOn -> parts.add("Zeitstempel aus")
            isStamping -> parts.add("Stempel wird geholt …")
            pending > 0 -> parts.add("$pending Stempel ausstehend")
            last != null -> parts.add("Stempel ${relative(last)}")
            else -> parts.add("noch kein Stempel")
        }
        return parts.joinToString(" · ")
    }

    fun relative(date: Instant): String {
        val zone = ZoneId.systemDefault()
        val localDate = date.atZone(zone).toLocalDate()
        val timeFmt = DateTimeFormatter.ofPattern("HH:mm", Locale.GERMAN).withZone(zone)
        return if (localDate == LocalDate.now(zone)) {
            "heute ${timeFmt.format(date)}"
        } else {
            DateTimeFormatter.ofPattern("dd.MM.yyyy, HH:mm", Locale.GERMAN).withZone(zone).format(date)
        }
    }
}
