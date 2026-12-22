package de.zadur.core.model

import org.yaml.snakeyaml.DumperOptions
import org.yaml.snakeyaml.LoaderOptions
import org.yaml.snakeyaml.Yaml
import org.yaml.snakeyaml.constructor.SafeConstructor
import org.yaml.snakeyaml.emitter.Emitter
import org.yaml.snakeyaml.nodes.MappingNode
import org.yaml.snakeyaml.nodes.Node
import org.yaml.snakeyaml.nodes.NodeTuple
import org.yaml.snakeyaml.nodes.ScalarNode
import org.yaml.snakeyaml.nodes.SequenceNode
import org.yaml.snakeyaml.nodes.Tag
import org.yaml.snakeyaml.resolver.Resolver
import org.yaml.snakeyaml.serializer.Serializer
import java.io.StringReader
import java.io.StringWriter

/** Preserves unknown YAML keys cleanly across round-trips. */
data class UnknownYamlKey(val key: String, val valueYaml: String)

/** YAML helper matching Zadur's block style, unlimited line width, real umlauts, and LF endings. */
object YamlCodec {
    private fun newYaml(): Yaml {
        val loaderOptions = LoaderOptions().apply {
            isAllowDuplicateKeys = true
            maxAliasesForCollections = 50
            codePointLimit = 10 * 1024 * 1024
        }
        val dumperOptions = DumperOptions().apply {
            defaultFlowStyle = DumperOptions.FlowStyle.BLOCK
            isAllowUnicode = true
            width = Int.MAX_VALUE
            lineBreak = DumperOptions.LineBreak.UNIX
        }
        return Yaml(SafeConstructor(loaderOptions), org.yaml.snakeyaml.representer.Representer(dumperOptions), dumperOptions, loaderOptions)
    }

    fun composeMapping(yamlText: String): MappingNode? {
        if (yamlText.isBlank()) return null
        val node = try {
            newYaml().compose(StringReader(yamlText))
        } catch (_: Exception) {
            return null
        }
        return node as? MappingNode
    }

    fun composeNode(yamlText: String): Node? {
        if (yamlText.isBlank()) return null
        return try {
            newYaml().compose(StringReader(yamlText))
        } catch (_: Exception) {
            null
        }
    }

    fun emit(node: Node): String {
        val options = DumperOptions().apply {
            defaultFlowStyle = DumperOptions.FlowStyle.BLOCK
            isAllowUnicode = true
            width = Int.MAX_VALUE
            lineBreak = DumperOptions.LineBreak.UNIX
            isExplicitStart = false
            isExplicitEnd = false
        }
        val writer = StringWriter()
        val emitter = Emitter(writer, options)
        val serializer = Serializer(emitter, Resolver(), options, null)
        serializer.open()
        serializer.serialize(node)
        serializer.close()
        return writer.toString().replace("\r\n", "\n")
    }

    fun scalar(value: String, quoted: Boolean = false, literal: Boolean = false): ScalarNode {
        val style = when {
            literal -> DumperOptions.ScalarStyle.LITERAL
            quoted -> DumperOptions.ScalarStyle.DOUBLE_QUOTED
            needsQuoting(value) -> DumperOptions.ScalarStyle.DOUBLE_QUOTED
            else -> DumperOptions.ScalarStyle.PLAIN
        }
        return ScalarNode(Tag.STR, value, null, null, style)
    }

    fun intScalar(value: Int): ScalarNode =
        ScalarNode(Tag.INT, value.toString(), null, null, DumperOptions.ScalarStyle.PLAIN)

    fun boolScalar(value: Boolean): ScalarNode =
        ScalarNode(Tag.BOOL, value.toString(), null, null, DumperOptions.ScalarStyle.PLAIN)

    fun sequence(items: List<Node>): SequenceNode =
        SequenceNode(Tag.SEQ, items, DumperOptions.FlowStyle.BLOCK)

    fun mapping(pairs: List<Pair<Node, Node>>): MappingNode =
        MappingNode(Tag.MAP, pairs.map { NodeTuple(it.first, it.second) }, DumperOptions.FlowStyle.BLOCK)

    fun strMapping(pairs: List<Pair<String, Node>>): MappingNode =
        mapping(pairs.map { scalar(it.first) to it.second })

    fun MappingNode.find(key: String): Node? =
        value.firstOrNull { (it.keyNode as? ScalarNode)?.value == key }?.valueNode

    fun Node?.asString(): String? = (this as? ScalarNode)?.value

    fun Node?.asInt(): Int? = (this as? ScalarNode)?.value?.trim()?.toIntOrNull()

    fun Node?.asStringList(): List<String> = when (this) {
        is SequenceNode -> value.mapNotNull { it.asString() }
        is ScalarNode -> listOf(value)
        else -> emptyList()
    }

    fun Node?.asFacts(): List<Fact> {
        val map = this as? MappingNode ?: return emptyList()
        return map.value.mapNotNull { tuple ->
            val k = tuple.keyNode.asString() ?: return@mapNotNull null
            val v = tuple.valueNode.asString() ?: return@mapNotNull null
            Fact(k, v)
        }
    }

    fun factsNode(facts: List<Fact>): MappingNode? {
        val clean = facts.filter { it.key.isNotEmpty() && it.value.trim().isNotEmpty() }
        if (clean.isEmpty()) return null
        return mapping(clean.map { scalar(it.key, quoted = true) to scalar(it.value, quoted = true) })
    }

    fun unknownKeys(map: MappingNode, knownKeys: Set<String>): List<UnknownYamlKey> =
        map.value.mapNotNull { tuple ->
            val k = tuple.keyNode.asString() ?: return@mapNotNull null
            if (k in knownKeys) return@mapNotNull null
            UnknownYamlKey(k, emit(tuple.valueNode))
        }

    private fun needsQuoting(s: String): Boolean {
        if (s.isEmpty()) return true
        if (s.first().isWhitespace() || s.last().isWhitespace()) return true
        if (s.contains('\n') || s.contains('\r')) return true
        val lower = s.lowercase()
        if (lower in setOf("true", "false", "null", "~", "yes", "no", "on", "off")) return true
        if (s.toDoubleOrNull() != null) return true
        val specialStart = setOf('!', '&', '*', '?', '|', '-', '<', '>', '=', '%', '@', '`', '[', ']', '{', '}', ',', '#', '\'', '"')
        if (s.first() in specialStart) return true
        if (s.contains(": ") || s.endsWith(":") || s.contains(" #")) return true
        return false
    }
}
