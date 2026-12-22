package de.zadur.core.model

import de.zadur.core.model.YamlCodec.asFacts
import de.zadur.core.model.YamlCodec.asString
import org.yaml.snakeyaml.nodes.Node

enum class SceneStatus(val rawValue: String, val label: String) {
    DRAFT("draft", "Entwurf"),
    REVISED("revised", "Überarbeitet"),
    DONE("done", "Fertig");

    companion object {
        fun fromRaw(raw: String?): SceneStatus? = entries.firstOrNull { it.rawValue == raw }
    }
}

/**
 * A scene file: optional YAML front matter plus prose.
 * Preserves front matter byte-for-byte unless metadata changes.
 */
data class SceneFile(
    val id: String,
    val body: String = "",
    private val metaYaml: LinkedHashMap<String, String> = LinkedHashMap(),
    private val rawHeader: String? = null
) {
    constructor(id: String, body: String = "", title: String?) : this(
        id = id,
        body = body,
        metaYaml = LinkedHashMap<String, String>().apply {
            if (!title.isNullOrEmpty()) {
                put("title", YamlCodec.emit(YamlCodec.scalar(title)).trimEnd('\n'))
            }
        },
        rawHeader = null
    )

    val title: String?
        get() = metaNode("title").asString()?.takeIf { it.isNotEmpty() }

    val status: SceneStatus?
        get() = SceneStatus.fromRaw(metaNode("status").asString())

    val synopsis: String?
        get() = metaNode("synopsis").asString()?.takeIf { it.isNotEmpty() }

    val factList: List<Fact>
        get() = metaNode("facts").asFacts()

    val displayTitle: String
        get() = title ?: TextStats.opening(body).ifEmpty { "Leere Szene" }

    fun withTitle(newTitle: String?): SceneFile =
        setMeta("title", newTitle?.takeIf { it.isNotEmpty() }?.let { YamlCodec.scalar(it) })

    fun withStatus(newStatus: SceneStatus?): SceneFile =
        setMeta("status", newStatus?.let { YamlCodec.scalar(it.rawValue) })

    fun withSynopsis(newSynopsis: String?): SceneFile =
        setMeta("synopsis", newSynopsis?.takeIf { it.isNotEmpty() }?.let { YamlCodec.scalar(it) })

    fun withFacts(facts: List<Fact>): SceneFile =
        setMeta("facts", YamlCodec.factsNode(facts))

    fun withBody(newBody: String): SceneFile = copy(body = newBody)

    private fun metaNode(key: String): Node? =
        metaYaml[key]?.let { YamlCodec.composeNode(it) }

    private fun setMeta(key: String, node: Node?): SceneFile {
        val serializedValue = node?.let { YamlCodec.emit(it).trimEnd('\n') }
        if (metaYaml[key] == serializedValue) return this
        val next = LinkedHashMap(metaYaml)
        if (serializedValue == null) next.remove(key) else next[key] = serializedValue
        return copy(metaYaml = next, rawHeader = null)
    }

    fun serialized(): String {
        val normalizedBody = body.replace("\r\n", "\n")
        if (rawHeader != null) return rawHeader + normalizedBody
        if (metaYaml.isEmpty()) return normalizedBody
        val pairs = metaYaml.entries.map { (k, v) ->
            val node = YamlCodec.composeNode(v) ?: YamlCodec.scalar(v)
            YamlCodec.scalar(k) to node
        }
        val yaml = YamlCodec.emit(YamlCodec.mapping(pairs))
        return "---\n$yaml---\n$normalizedBody"
    }

    companion object {
        const val FOLDER = "scenes"
        const val DEVICE_FOLDER = ".local"

        data class FrontMatterSplit(val header: String, val yaml: String, val body: String)

        fun splitFrontMatter(text: String): FrontMatterSplit? {
            val normalized = text.replace("\r\n", "\n")
            if (!normalized.startsWith("---\n")) return null
            val afterOpen = 4
            var searchStart = afterOpen
            while (searchStart <= normalized.length) {
                val close = normalized.indexOf("---", searchStart)
                if (close < 0) return null
                val atLineStart = close == afterOpen || normalized[close - 1] == '\n'
                val lineEnd = close + 3
                val atLineEnd = lineEnd == normalized.length || normalized[lineEnd] == '\n'
                if (atLineStart && atLineEnd) {
                    val headerEnd = if (lineEnd == normalized.length) lineEnd else lineEnd + 1
                    val yaml = normalized.substring(afterOpen, close)
                    return FrontMatterSplit(
                        header = normalized.substring(0, headerEnd),
                        yaml = yaml,
                        body = normalized.substring(headerEnd)
                    )
                }
                searchStart = close + 3
            }
            return null
        }

        fun parse(id: String, text: String): SceneFile {
            val normalized = text.replace("\r\n", "\n")
            val split = splitFrontMatter(normalized) ?: return SceneFile(id = id, body = normalized)
            val map = YamlCodec.composeMapping(split.yaml) ?: return SceneFile(id = id, body = normalized)
            val meta = LinkedHashMap<String, String>()
            for (tuple in map.value) {
                val k = tuple.keyNode.asString() ?: continue
                meta[k] = YamlCodec.emit(tuple.valueNode).trimEnd('\n')
            }
            return SceneFile(id = id, body = split.body, metaYaml = meta, rawHeader = split.header)
        }

        fun mergingFrontMatter(base: SceneFile?, ours: SceneFile, theirs: SceneFile): SceneFile {
            if (ours.metaYaml == theirs.metaYaml) return ours
            val keys = LinkedHashSet<String>().apply {
                addAll(ours.metaYaml.keys)
                addAll(theirs.metaYaml.keys)
            }
            val merged = LinkedHashMap<String, String>()
            for (k in keys) {
                val b = base?.metaYaml?.get(k)
                val o = ours.metaYaml[k]
                val t = theirs.metaYaml[k]
                val chosen = if (o == b) t else o
                if (chosen != null) merged[k] = chosen
            }
            return if (merged == ours.metaYaml) ours else ours.copy(metaYaml = merged, rawHeader = null)
        }

        data class MergeResult(val scene: SceneFile, val bothChangedProse: Boolean)

        fun mergingParts(base: SceneFile?, ours: SceneFile, theirs: SceneFile): MergeResult {
            val merged = mergingFrontMatter(base, ours, theirs)
            return when {
                ours.body == theirs.body || base?.body == theirs.body -> MergeResult(merged.copy(body = ours.body), false)
                base?.body == ours.body -> MergeResult(merged.copy(body = theirs.body), false)
                else -> MergeResult(merged.copy(body = ours.body), true)
            }
        }
    }
}
