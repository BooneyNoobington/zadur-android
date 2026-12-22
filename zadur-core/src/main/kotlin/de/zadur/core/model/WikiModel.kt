package de.zadur.core.model

import de.zadur.core.model.YamlCodec.asFacts
import de.zadur.core.model.YamlCodec.asString
import de.zadur.core.model.YamlCodec.find
import org.yaml.snakeyaml.nodes.Node
import org.yaml.snakeyaml.nodes.SequenceNode
import java.io.File

enum class WikiKind(val rawValue: String, val label: String, val plural: String) {
    CHARACTER("character", "Figur", "Figuren"),
    PLACE("place", "Ort", "Orte"),
    TERM("term", "Begriff", "Begriffe"),
    NOTE("note", "Notiz", "Notizen");

    companion object {
        fun fromRaw(raw: String?): WikiKind = entries.firstOrNull { it.rawValue == raw } ?: NOTE
    }
}

/** A wiki entry in `wiki/<slug>.md`: front matter + free text. */
data class WikiEntry(
    val id: String,
    val title: String,
    val kind: WikiKind = WikiKind.CHARACTER,
    val aliases: List<String> = emptyList(),
    val facts: List<Fact> = emptyList(),
    val body: String = "",
    val notMeant: List<String> = emptyList(),
    val unknown: List<UnknownYamlKey> = emptyList()
) {
    val path: String get() = "$FOLDER/$id.md"

    val names: List<String>
        get() = (listOf(title) + aliases).map { it.trim() }.filter { it.length >= 2 }

    val summary: String
        get() = body.split('\n')
            .map { it.trim().trimStart('#').trim() }
            .firstOrNull { it.isNotEmpty() } ?: ""

    fun serialized(): String {
        fun str(s: String): Node = YamlCodec.scalar(s, quoted = true)
        val pairs = mutableListOf<Pair<Node, Node>>(
            YamlCodec.scalar("title") to str(title),
            YamlCodec.scalar("kind") to YamlCodec.scalar(kind.rawValue)
        )
        val cleanAliases = aliases.map { it.trim() }.filter { it.isNotEmpty() }
        if (cleanAliases.isNotEmpty()) {
            pairs.add(YamlCodec.scalar("aliases") to YamlCodec.sequence(cleanAliases.map(::str)))
        }
        YamlCodec.factsNode(facts)?.let { pairs.add(YamlCodec.scalar("facts") to it) }
        val cleanNotMeant = notMeant.map { it.trim() }.filter { it.isNotEmpty() }
        if (cleanNotMeant.isNotEmpty()) {
            pairs.add(YamlCodec.scalar("notMeant") to YamlCodec.sequence(cleanNotMeant.map(::str)))
        }
        for (extra in unknown) {
            val node = YamlCodec.composeNode(extra.valueYaml) ?: YamlCodec.scalar(extra.valueYaml)
            pairs.add(YamlCodec.scalar(extra.key) to node)
        }
        return "---\n${YamlCodec.emit(YamlCodec.mapping(pairs))}---\n${body.replace("\r\n", "\n")}"
    }

    companion object {
        const val FOLDER = "wiki"
        private val KNOWN_KEYS = setOf("title", "kind", "aliases", "facts", "notMeant")

        fun parse(id: String, text: String): WikiEntry {
            val normalized = text.replace("\r\n", "\n")
            val split = SceneFile.splitFrontMatter(normalized)
                ?: return WikiEntry(id = id, title = id, kind = WikiKind.NOTE, body = normalized)
            val map = YamlCodec.composeMapping(split.yaml)
                ?: return WikiEntry(id = id, title = id, kind = WikiKind.NOTE, body = normalized)
            return WikiEntry(
                id = id,
                title = map.find("title").asString() ?: id,
                kind = WikiKind.fromRaw(map.find("kind").asString()),
                aliases = (map.find("aliases") as? SequenceNode)?.value?.mapNotNull { it.asString() } ?: emptyList(),
                facts = map.find("facts").asFacts(),
                body = split.body,
                notMeant = (map.find("notMeant") as? SequenceNode)?.value?.mapNotNull { it.asString() } ?: emptyList(),
                unknown = YamlCodec.unknownKeys(map, KNOWN_KEYS)
            )
        }
    }
}

/** Recognises wiki names in prose with German genitive `-s`, `'s`, and `-ens`. */
object WikiMatcher {
    data class Match(val range: Utf16Range, val name: String)

    private const val SUFFIX = """(?:s|’s|'s|(?<=[sßxzSXZ])ens)?"""

    fun regex(names: Collection<String>): Regex? {
        val unique = names.map { it.trim() }.filter { it.isNotEmpty() }.toSet().sortedByDescending { it.length }
        if (unique.isEmpty()) return null
        val alternatives = unique.joinToString("|") { Regex.escape(it) }
        return try {
            Regex("""(?<![\p{L}\p{N}])($alternatives)$SUFFIX(?![\p{L}\p{N}])""")
        } catch (_: Exception) {
            null
        }
    }

    fun matches(text: String, regex: Regex, excluding: Set<String> = emptySet()): List<Match> =
        regex.findAll(text).mapNotNull { m ->
            val whole = m.value
            if (whole in excluding) return@mapNotNull null
            Match(Utf16Range(m.range.first, m.range.last + 1), m.groupValues[1])
        }.toList()
}

/** A book's `wiki/` folder. */
class WikiFolder(val bookDir: File) {
    private val dir: File get() = File(bookDir, WikiEntry.FOLDER)

    fun entries(): List<WikiEntry> {
        val files = dir.listFiles()?.filter { it.isFile && it.name.lowercase().endsWith(".md") } ?: return emptyList()
        val order = WikiKind.entries.withIndex().associate { it.value to it.index }
        return files.mapNotNull { file ->
            try {
                WikiEntry.parse(file.name.dropLast(3), file.readText(Charsets.UTF_8))
            } catch (_: Exception) {
                null
            }
        }.sortedWith(compareBy({ order[it.kind] ?: 99 }, { it.title.lowercase() }))
    }

    fun save(entry: WikiEntry) {
        dir.mkdirs()
        val data = entry.serialized().toByteArray(Charsets.UTF_8)
        val target = File(bookDir, entry.path)
        if (target.isFile && target.readBytes().contentEquals(data)) return
        val tmp = File(target.parentFile, "${target.name}.tmp")
        tmp.writeBytes(data)
        if (!tmp.renameTo(target)) {
            target.writeBytes(data)
            tmp.delete()
        }
    }

    fun create(title: String, kind: WikiKind): WikiEntry {
        val existing = entries().map { it.id.lowercase() }.toSet()
        val baseSlug = Slug.make(title)
        var id = baseSlug
        var counter = 2
        while (id.lowercase() in existing) {
            id = "$baseSlug-$counter"
            counter++
        }
        val entry = WikiEntry(id = id, title = title.trim(), kind = kind)
        save(entry)
        return entry
    }

    fun delete(entry: WikiEntry) {
        File(bookDir, entry.path).delete()
    }

    fun entryNamed(name: String): WikiEntry? {
        val wanted = name.trim()
        return entries().firstOrNull { wanted in it.names }
    }

    fun appearances(entry: WikiEntry, sceneIds: List<String>, text: (String) -> String?): List<Pair<String, Int>> {
        val allNames = entries().flatMap { it.names } + entry.names
        val regex = WikiMatcher.regex(allNames) ?: return emptyList()
        val ownNames = entry.names.toSet()
        val excluded = entry.notMeant.toSet()
        return sceneIds.mapNotNull { id ->
            val body = text(id) ?: return@mapNotNull null
            val count = WikiMatcher.matches(TextStats.stripComments(body), regex, excluded)
                .count { it.name in ownNames }
            if (count > 0) id to count else null
        }
    }

    fun firstMention(entry: WikiEntry, text: String): Utf16Range? {
        val ownNames = entry.names.toSet()
        val regex = WikiMatcher.regex(entries().flatMap { it.names } + entry.names) ?: return null
        return WikiMatcher.matches(text, regex, entry.notMeant.toSet())
            .firstOrNull { it.name in ownNames }?.range
    }
}
