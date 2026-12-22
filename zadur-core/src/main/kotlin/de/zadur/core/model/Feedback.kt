package de.zadur.core.model

import de.zadur.core.model.YamlCodec.asString
import de.zadur.core.model.YamlCodec.find
import org.yaml.snakeyaml.nodes.MappingNode
import org.yaml.snakeyaml.nodes.Node
import org.yaml.snakeyaml.nodes.SequenceNode
import java.io.File
import java.time.LocalDate
import java.time.format.DateTimeFormatter

data class WordComment(
    val author: String,
    val text: String,
    val anchor: String,
    val placed: Boolean = false
)

data class Surroundings(
    val before: String = "",
    val after: String = ""
)

data class FeedbackEntry(
    val id: String,
    val from: String,
    val received: LocalDate,
    val refersTo: String? = null,
    val isDone: Boolean = false,
    val text: String = "",
    val attachments: List<String> = emptyList(),
    val wordComments: List<WordComment> = emptyList(),
    val unknown: List<UnknownYamlKey> = emptyList()
) {
    val path: String get() = "$FOLDER/$id.md"
    val openComments: List<WordComment> get() = wordComments.filterNot { it.placed }

    fun serialized(): String {
        fun str(s: String): Node = YamlCodec.scalar(s, quoted = true)
        val pairs = mutableListOf<Pair<Node, Node>>(
            YamlCodec.scalar("from") to str(from),
            YamlCodec.scalar("received") to YamlCodec.scalar(received.format(DAY_FMT))
        )
        refersTo?.let { pairs.add(YamlCodec.scalar("refersTo") to str(it)) }
        pairs.add(YamlCodec.scalar("status") to YamlCodec.scalar(if (isDone) "done" else "open"))
        if (attachments.isNotEmpty()) {
            pairs.add(YamlCodec.scalar("attachments") to YamlCodec.sequence(attachments.map(::str)))
        }
        if (wordComments.isNotEmpty()) {
            pairs.add(
                YamlCodec.scalar("wordComments") to YamlCodec.sequence(
                    wordComments.map { c ->
                        YamlCodec.strMapping(
                            listOf(
                                "author" to str(c.author),
                                "anchor" to str(c.anchor),
                                "text" to str(c.text),
                                "placed" to YamlCodec.boolScalar(c.placed)
                            )
                        )
                    }
                )
            )
        }
        for (extra in unknown) {
            val node = YamlCodec.composeNode(extra.valueYaml) ?: YamlCodec.scalar(extra.valueYaml)
            pairs.add(YamlCodec.scalar(extra.key) to node)
        }
        return "---\n${YamlCodec.emit(YamlCodec.mapping(pairs))}---\n${text.replace("\r\n", "\n")}"
    }

    companion object {
        const val FOLDER = "feedback"
        const val ATTACHMENTS_FOLDER = "feedback/attachments"
        val DAY_FMT: DateTimeFormatter = DateTimeFormatter.ISO_LOCAL_DATE
        private val KNOWN_KEYS = setOf("from", "received", "refersTo", "status", "attachments", "wordComments")

        fun parse(id: String, raw: String): FeedbackEntry? {
            val normalized = raw.replace("\r\n", "\n")
            val split = SceneFile.splitFrontMatter(normalized) ?: return null
            val map = YamlCodec.composeMapping(split.yaml) ?: return null
            val received = map.find("received").asString()?.let {
                try {
                    LocalDate.parse(it.trim(), DAY_FMT)
                } catch (_: Exception) {
                    LocalDate.EPOCH
                }
            } ?: LocalDate.EPOCH
            val wordComments = (map.find("wordComments") as? SequenceNode)?.value?.mapNotNull { n ->
                val m = n as? MappingNode ?: return@mapNotNull null
                WordComment(
                    author = m.find("author").asString().orEmpty(),
                    text = m.find("text").asString().orEmpty(),
                    anchor = m.find("anchor").asString().orEmpty(),
                    placed = m.find("placed").asString() == "true"
                )
            } ?: emptyList()
            return FeedbackEntry(
                id = id,
                from = map.find("from").asString().orEmpty(),
                received = received,
                refersTo = map.find("refersTo").asString(),
                isDone = map.find("status").asString() == "done",
                text = split.body,
                attachments = (map.find("attachments") as? SequenceNode)?.value?.mapNotNull { it.asString() } ?: emptyList(),
                wordComments = wordComments,
                unknown = YamlCodec.unknownKeys(map, KNOWN_KEYS)
            )
        }
    }
}

class FeedbackFolder(val bookDir: File) {
    private val dir: File get() = File(bookDir, FeedbackEntry.FOLDER)
    private val attachmentsDir: File get() = File(bookDir, FeedbackEntry.ATTACHMENTS_FOLDER)

    fun entries(): List<FeedbackEntry> {
        val files = dir.listFiles()?.filter { it.isFile && it.name.endsWith(".md") } ?: return emptyList()
        return files.mapNotNull { entry(it.name.dropLast(3)) }
            .sortedWith(compareBy<FeedbackEntry> { if (it.isDone) 1 else 0 }.thenByDescending { it.received }.thenBy { it.id })
    }

    fun entry(id: String): FeedbackEntry? {
        val file = File(dir, "$id.md")
        if (!file.isFile) return null
        return FeedbackEntry.parse(id, file.readText(Charsets.UTF_8))
    }

    fun save(entry: FeedbackEntry) {
        dir.mkdirs()
        val target = File(bookDir, entry.path)
        val tmp = File(target.parentFile, "${target.name}.tmp")
        tmp.writeText(entry.serialized(), Charsets.UTF_8)
        if (!tmp.renameTo(target)) {
            target.writeText(entry.serialized(), Charsets.UTF_8)
            tmp.delete()
        }
    }

    fun add(
        from: String,
        received: LocalDate = LocalDate.now(),
        refersTo: String? = null,
        text: String,
        attachmentFiles: List<File> = emptyList(),
        wordComments: List<WordComment> = emptyList(),
        sanitizePhoto: ((File) -> ByteArray?)? = null
    ): FeedbackEntry {
        val day = received.format(FeedbackEntry.DAY_FMT)
        val id = "$day-${Slug.make(from.ifBlank { "Rueckmeldung" })}-${ZadurId.make()}"
        val savedAttachments = mutableListOf<String>()
        try {
            for (file in attachmentFiles) {
                attachmentsDir.mkdirs()
                val target = freePlace("$id-${file.name}")
                val stripped = sanitizePhoto?.invoke(file)
                if (stripped != null) {
                    target.writeBytes(stripped)
                } else {
                    file.copyTo(target, overwrite = true)
                }
                savedAttachments.add("${FeedbackEntry.ATTACHMENTS_FOLDER}/${target.name}")
            }
            val entry = FeedbackEntry(
                id = id,
                from = from,
                received = received,
                refersTo = refersTo,
                text = text,
                attachments = savedAttachments,
                wordComments = wordComments
            )
            save(entry)
            return entry
        } catch (e: Exception) {
            for (p in savedAttachments) attachment(p)?.delete()
            throw e
        }
    }

    private fun freePlace(name: String): File {
        var place = File(attachmentsDir, name)
        val dot = name.lastIndexOf('.')
        val base = if (dot > 0) name.substring(0, dot) else name
        val ext = if (dot > 0) name.substring(dot) else ""
        var counter = 2
        while (place.exists()) {
            place = File(attachmentsDir, "$base-$counter$ext")
            counter++
        }
        return place
    }

    fun attachment(path: String): File? {
        val prefix = "${FeedbackEntry.ATTACHMENTS_FOLDER}/"
        val name = if (path.startsWith(prefix)) path.removePrefix(prefix) else path
        if (name.isEmpty() || name == "." || name == ".." || '/' in name || '\\' in name || '\u0000' in name) {
            return null
        }
        return File(attachmentsDir, name)
    }

    fun delete(entry: FeedbackEntry) {
        File(bookDir, entry.path).delete()
        for (p in entry.attachments) attachment(p)?.delete()
    }

    fun markPlaced(commentIndices: List<Int>, entry: FeedbackEntry) {
        val current = entry(entry.id) ?: return
        val updated = current.wordComments.toMutableList()
        for (idx in commentIndices) {
            val target = entry.wordComments.getOrNull(idx) ?: continue
            val same = updated.indices.filter { updated[it] == target }
            val chosen = if (idx in same) idx else same.firstOrNull() ?: continue
            updated[chosen] = updated[chosen].copy(placed = true)
        }
        save(current.copy(wordComments = updated))
    }

    fun surroundings(entry: FeedbackEntry): List<Surroundings?> {
        val found = entry.attachments
            .filter { it.lowercase().endsWith(".docx") }
            .flatMap { path -> attachment(path)?.let { try { WordDocument.comments(it) } catch (_: Exception) { emptyList() } } ?: emptyList() }
            .toMutableList()
        return entry.wordComments.map { comment ->
            val idx = found.indexOfFirst {
                it.comment.author == comment.author &&
                    it.comment.text == comment.text &&
                    it.comment.anchor == comment.anchor
            }
            if (idx < 0) null
            else {
                val item = found.removeAt(idx)
                Surroundings(item.before, item.after)
            }
        }
    }

    companion object {
        fun displayName(attachmentPath: String, entry: FeedbackEntry): String {
            val name = attachmentPath.substringAfterLast('/')
            return if (name.startsWith("${entry.id}-")) name.removePrefix("${entry.id}-") else name
        }
    }
}
