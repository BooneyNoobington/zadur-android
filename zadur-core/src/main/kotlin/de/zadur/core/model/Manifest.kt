package de.zadur.core.model

import de.zadur.core.model.YamlCodec.asFacts
import de.zadur.core.model.YamlCodec.asInt
import de.zadur.core.model.YamlCodec.asString
import de.zadur.core.model.YamlCodec.asStringList
import de.zadur.core.model.YamlCodec.find
import org.yaml.snakeyaml.nodes.MappingNode
import org.yaml.snakeyaml.nodes.Node
import org.yaml.snakeyaml.nodes.SequenceNode
import java.text.Collator
import java.time.Year
import java.util.Locale

/** A quick fact: "Datum: 14.3.1953", "Ort: [[Hafen]]". */
data class Fact(val key: String, val value: String) {
    val displayValue: String
        get() = value.replace("[[", "").replace("]]", "")

    val linkedTitle: String?
        get() = if (value.startsWith("[[") && value.endsWith("]]") && value.length > 4) {
            value.substring(2, value.length - 2)
        } else null

    companion object {
        fun setting(key: String, value: String, inFacts: List<Fact>): List<Fact> {
            val result = inFacts.toMutableList()
            val idx = result.indexOfFirst { it.key == key }
            if (idx >= 0) result[idx] = Fact(key, value) else result.add(Fact(key, value))
            return result.filter { it.value.trim().isNotEmpty() }
        }
    }
}

enum class PageKind(val rawValue: String, val label: String) {
    DEDICATION("dedication", "Widmung"),
    EPIGRAPH("epigraph", "Motto"),
    FOREWORD("foreword", "Vorwort"),
    AFTERWORD("afterword", "Nachwort"),
    ACKNOWLEDGEMENTS("acknowledgements", "Danksagung"),
    PAGE("page", "Weitere Seite");

    fun title(language: String): String {
        if (!language.lowercase().startsWith("en")) {
            return if (this == PAGE) "Seite" else label
        }
        return when (this) {
            DEDICATION -> "Dedication"
            EPIGRAPH -> "Epigraph"
            FOREWORD -> "Foreword"
            AFTERWORD -> "Afterword"
            ACKNOWLEDGEMENTS -> "Acknowledgements"
            PAGE -> "Page"
        }
    }

    val hasHeading: Boolean get() = this != DEDICATION && this != EPIGRAPH
    val belongsInFront: Boolean get() = this == DEDICATION || this == EPIGRAPH || this == FOREWORD
    val rank: Int get() = entries.indexOf(this)

    val epubType: String?
        get() = when (this) {
            DEDICATION -> "dedication"
            EPIGRAPH -> "epigraph"
            FOREWORD -> "foreword"
            AFTERWORD -> "afterword"
            ACKNOWLEDGEMENTS -> "acknowledgments"
            PAGE -> null
        }

    val explanation: String
        get() = if (hasHeading) {
            "Steht mit dem Titel als Überschrift vor oder nach der Geschichte. Zählt nicht zu den Wörtern des Buchs."
        } else {
            "Steht ohne Überschrift auf einer eigenen Seite, im Buch auf einer rechten. Der Titel ist nur für das Inhaltsverzeichnis in Zadur."
        }

    companion object {
        fun fromRaw(raw: String?): PageKind = entries.firstOrNull { it.rawValue == raw } ?: PAGE
    }
}

data class BookPage(val kind: String, val sceneId: String) {
    constructor(kind: PageKind, sceneId: String) : this(kind.rawValue, sceneId)
    val pageKind: PageKind get() = PageKind.fromRaw(kind)
}

sealed interface StructureNode {
    val id: String

    data class ChapterNode(val chapter: Chapter) : StructureNode {
        override val id: String get() = chapter.id
    }

    data class PartNode(val part: Part) : StructureNode {
        override val id: String get() = part.id
    }
}

data class Chapter(
    val id: String,
    val title: String,
    val sceneIds: List<String> = emptyList(),
    val facts: List<Fact> = emptyList()
)

data class Part(
    val id: String,
    val title: String,
    val chapters: List<Chapter> = emptyList(),
    val facts: List<Fact> = emptyList()
)

class ManifestException(message: String) : Exception("manuscript.yaml ist ungültig: $message")

/** `manuscript.yaml`: book metadata and structure (order of parts, chapters, scenes, book pages). */
data class Manifest(
    val format: Int = CURRENT_FORMAT,
    val title: String,
    val authors: List<String> = emptyList(),
    val language: String = "de",
    val quotes: QuoteStyle? = null,
    val year: Int? = null,
    val license: String? = null,
    val rights: String? = null,
    val cover: String? = null,
    val epubCss: String? = null,
    val factFields: List<String>? = null,
    val words: List<String>? = null,
    val wordGoal: Int? = null,
    val front: List<BookPage> = emptyList(),
    val structure: List<StructureNode> = emptyList(),
    val back: List<BookPage> = emptyList(),
    val unknown: List<UnknownYamlKey> = emptyList()
) {
    val quoteStyle: QuoteStyle get() = quotes ?: QuoteStyle.standard(language)
    val sceneFactFields: List<String> get() = factFields ?: DEFAULT_FACT_FIELDS

    val chapters: List<Chapter>
        get() = structure.flatMap { node ->
            when (node) {
                is StructureNode.ChapterNode -> listOf(node.chapter)
                is StructureNode.PartNode -> node.part.chapters
            }
        }

    val sceneIds: List<String> get() = chapters.flatMap { it.sceneIds }
    val pageSceneIds: List<String> get() = (front + back).map { it.sceneId }
    val textIds: List<String> get() = front.map { it.sceneId } + sceneIds + back.map { it.sceneId }

    fun page(sceneId: String): BookPage? = (front + back).firstOrNull { it.sceneId == sceneId }
    fun hasText(sceneId: String): Boolean = page(sceneId) != null || chapterContaining(sceneId) != null

    val allIds: Set<String>
        get() = buildSet {
            addAll(sceneIds)
            addAll(pageSceneIds)
            for (node in structure) {
                when (node) {
                    is StructureNode.ChapterNode -> add(node.chapter.id)
                    is StructureNode.PartNode -> {
                        add(node.part.id)
                        node.part.chapters.forEach { add(it.id) }
                    }
                }
            }
        }

    fun chapterContaining(sceneId: String): Chapter? = chapters.firstOrNull { sceneId in it.sceneIds }
    fun chapterById(id: String): Chapter? = chapters.firstOrNull { it.id == id }

    fun partContainingChapter(chapterId: String): Part? =
        structure.filterIsInstance<StructureNode.PartNode>()
            .map { it.part }
            .firstOrNull { p -> p.chapters.any { it.id == chapterId } }

    fun updateChapter(id: String, transform: (Chapter) -> Chapter): Manifest {
        val next = structure.map { node ->
            when (node) {
                is StructureNode.ChapterNode -> if (node.chapter.id == id) StructureNode.ChapterNode(transform(node.chapter)) else node
                is StructureNode.PartNode -> {
                    if (node.part.chapters.any { it.id == id }) {
                        StructureNode.PartNode(node.part.copy(chapters = node.part.chapters.map {
                            if (it.id == id) transform(it) else it
                        }))
                    } else node
                }
            }
        }
        return copy(structure = next)
    }

    fun updatePart(id: String, transform: (Part) -> Part): Manifest =
        copy(structure = structure.map { node ->
            if (node is StructureNode.PartNode && node.part.id == id) StructureNode.PartNode(transform(node.part)) else node
        })

    fun removeScene(sceneId: String): Manifest {
        var m = this
        for (c in m.chapters) {
            if (sceneId in c.sceneIds) {
                m = m.updateChapter(c.id) { it.copy(sceneIds = it.sceneIds.filterNot { sid -> sid == sceneId }) }
            }
        }
        return m.copy(
            front = m.front.filterNot { it.sceneId == sceneId },
            back = m.back.filterNot { it.sceneId == sceneId }
        )
    }

    fun insertPage(page: BookPage, inFront: Boolean? = null): Manifest {
        val cleaned = removeScene(page.sceneId)
        val goFront = inFront ?: page.pageKind.belongsInFront
        val list = (if (goFront) cleaned.front else cleaned.back).toMutableList()
        val idx = list.indexOfFirst { it.pageKind.rank > page.pageKind.rank }.let { if (it < 0) list.size else it }
        list.add(idx, page)
        return if (goFront) cleaned.copy(front = list) else cleaned.copy(back = list)
    }

    fun movePage(sceneId: String, by: Int): Manifest {
        val f = front.toMutableList()
        val b = back.toMutableList()
        val fi = f.indexOfFirst { it.sceneId == sceneId }
        if (fi >= 0) {
            val target = fi + by
            if (target >= f.size) {
                b.add(0, f.removeAt(fi))
            } else if (target >= 0) {
                val item = f.removeAt(fi)
                f.add(target, item)
            }
            return copy(front = f, back = b)
        }
        val bi = b.indexOfFirst { it.sceneId == sceneId }
        if (bi >= 0) {
            val target = bi + by
            if (target < 0) {
                f.add(b.removeAt(bi))
            } else if (target < b.size) {
                val item = b.removeAt(bi)
                b.add(target, item)
            }
            return copy(front = f, back = b)
        }
        return this
    }

    fun setPageKind(kind: PageKind, sceneId: String): Manifest = copy(
        front = front.map { if (it.sceneId == sceneId) it.copy(kind = kind.rawValue) else it },
        back = back.map { if (it.sceneId == sceneId) it.copy(kind = kind.rawValue) else it }
    )

    fun moveScene(sceneId: String, toChapterId: String, atIndex: Int): Manifest {
        val cleaned = removeScene(sceneId)
        return cleaned.updateChapter(toChapterId) { c ->
            val list = c.sceneIds.toMutableList()
            val clamped = atIndex.coerceIn(0, list.size)
            list.add(clamped, sceneId)
            c.copy(sceneIds = list)
        }
    }

    fun insertScene(sceneId: String, inChapterId: String, afterSceneId: String?): Manifest {
        val idx = chapterById(inChapterId)?.sceneIds?.indexOf(afterSceneId)?.takeIf { it >= 0 }?.plus(1)
            ?: Int.MAX_VALUE
        return moveScene(sceneId, inChapterId, idx)
    }

    fun moveStructureNode(containingChapterId: String, by: Int): Manifest {
        val topIdx = structure.indexOfFirst { it is StructureNode.ChapterNode && it.chapter.id == containingChapterId }
        if (topIdx >= 0) {
            val target = topIdx + by
            if (target !in structure.indices) return this
            val list = structure.toMutableList()
            val item = list.removeAt(topIdx)
            list.add(target, item)
            return copy(structure = list)
        }
        val updated = structure.map { node ->
            if (node is StructureNode.PartNode) {
                val idx = node.part.chapters.indexOfFirst { it.id == containingChapterId }
                if (idx >= 0) {
                    val target = idx + by
                    if (target in node.part.chapters.indices) {
                        val list = node.part.chapters.toMutableList()
                        val item = list.removeAt(idx)
                        list.add(target, item)
                        return@map StructureNode.PartNode(node.part.copy(chapters = list))
                    }
                }
            }
            node
        }
        return copy(structure = updated)
    }

    fun insertChapter(chapter: Chapter, afterChapterId: String?): Manifest {
        if (afterChapterId == null) return copy(structure = structure + StructureNode.ChapterNode(chapter))
        val out = mutableListOf<StructureNode>()
        var inserted = false
        for (node in structure) {
            when (node) {
                is StructureNode.ChapterNode -> {
                    out.add(node)
                    if (node.chapter.id == afterChapterId) {
                        out.add(StructureNode.ChapterNode(chapter))
                        inserted = true
                    }
                }
                is StructureNode.PartNode -> {
                    val cIdx = node.part.chapters.indexOfFirst { it.id == afterChapterId }
                    if (cIdx >= 0) {
                        val list = node.part.chapters.toMutableList()
                        list.add(cIdx + 1, chapter)
                        out.add(StructureNode.PartNode(node.part.copy(chapters = list)))
                        inserted = true
                    } else {
                        out.add(node)
                    }
                }
            }
        }
        if (!inserted) out.add(StructureNode.ChapterNode(chapter))
        return copy(structure = out)
    }

    fun removeChapter(chapterId: String): Manifest {
        val all = chapters
        val idx = all.indexOfFirst { it.id == chapterId }
        if (idx < 0 || all.size <= 1) return this
        val orphans = all[idx].sceneIds
        val heirId = if (idx > 0) all[idx - 1].id else all[idx + 1].id
        val nextStructure = structure.mapNotNull { node ->
            when (node) {
                is StructureNode.ChapterNode -> if (node.chapter.id == chapterId) null else node
                is StructureNode.PartNode -> StructureNode.PartNode(
                    node.part.copy(chapters = node.part.chapters.filterNot { it.id == chapterId })
                )
            }
        }
        return copy(structure = nextStructure).updateChapter(heirId) { it.copy(sceneIds = it.sceneIds + orphans) }
    }

    fun newSceneId(avoiding: Collection<String> = emptyList()): String =
        ZadurId.make(avoiding = allIds + avoiding)

    fun newChapterId(): String = ZadurId.make(prefix = "c", avoiding = allIds)

    val newChapterTitle: String get() = "Kapitel ${chapters.size + 1}"

    fun allowWord(word: String): Pair<Manifest, Boolean> {
        val trimmed = word.trim()
        if (trimmed.isEmpty() || (words != null && trimmed in words)) return this to false
        return copy(words = sortedWords((words ?: emptyList()) + trimmed)) to true
    }

    fun disallowWord(word: String): Manifest {
        val rest = (words ?: emptyList()).filterNot { it == word }
        return copy(words = rest.ifEmpty { null })
    }

    fun withWordGoal(goal: Int?): Manifest = copy(wordGoal = goal?.takeIf { it > 0 })

    fun withFactFields(fields: List<String>): Manifest =
        copy(factFields = if (fields == DEFAULT_FACT_FIELDS) null else fields)

    /** Part facts -> Chapter facts -> Scene's own facts. */
    fun effectiveFacts(sceneId: String, own: List<Fact>): List<Fact> {
        val result = mutableListOf<Fact>()
        fun apply(layer: List<Fact>) {
            for (f in layer) {
                if (f.value.trim().isEmpty()) continue
                val idx = result.indexOfFirst { it.key == f.key }
                if (idx >= 0) result[idx] = f else result.add(f)
            }
        }
        chapterContaining(sceneId)?.let { ch ->
            partContainingChapter(ch.id)?.let { p -> apply(p.facts) }
            apply(ch.facts)
        }
        apply(own)
        return result
    }

    fun factRows(scene: SceneFile): List<Fact> {
        val values = scene.factList.associate { it.key to it.value }
        val rows = sceneFactFields.map { Fact(it, values[it] ?: "") }.toMutableList()
        for (f in scene.factList) {
            if (f.key !in sceneFactFields) rows.add(f)
        }
        return rows
    }

    fun inheritedFact(key: String, sceneId: String): String? =
        effectiveFacts(sceneId, emptyList()).firstOrNull { it.key == key }?.displayValue

    fun setFact(key: String, value: String, scene: SceneFile): SceneFile {
        val list = scene.factList.toMutableList()
        val idx = list.indexOfFirst { it.key == key }
        if (idx >= 0) list[idx] = Fact(key, value) else list.add(Fact(key, value))
        val order = sceneFactFields
        val sorted = list.sortedBy { order.indexOf(it.key).let { i -> if (i < 0) Int.MAX_VALUE else i } }
        return scene.withFacts(sorted)
    }

    fun rightsStatement(fallbackYear: Int): String {
        val custom = rights?.trim()
        if (!custom.isNullOrEmpty()) return custom
        val names = authors.filter { it.isNotEmpty() }.joinToString(", ")
        return "© ${year ?: fallbackYear}" + if (names.isEmpty()) "" else " $names"
    }

    /** Adds a scene where `other` has it, or at the end of the last chapter. */
    fun place(id: String, like: Manifest?): Manifest {
        if (page(id) != null) return this
        val otherPage = like?.page(id)
        if (otherPage != null) {
            return insertPage(otherPage, inFront = otherPage in like.front)
        }
        val otherChapter = like?.chapterContaining(id)
        val ours = otherChapter?.let { chapterById(it.id) }
        if (otherChapter != null && ours != null) {
            val order = otherChapter.sceneIds
            val idxInOther = order.indexOf(id).coerceAtLeast(0)
            val pred = order.subList(0, idxInOther).asReversed().firstOrNull { it in ours.sceneIds }
            val pos = pred?.let { ours.sceneIds.indexOf(it) + 1 } ?: 0
            return moveScene(id, otherChapter.id, pos)
        }
        val last = chapters.lastOrNull() ?: return this
        return moveScene(id, last.id, Int.MAX_VALUE)
    }

    fun putBack(id: String, ours: Manifest?, theirs: Manifest?): Manifest =
        place(id, like = if (theirs?.hasText(id) == true) theirs else ours)

    fun yaml(): String {
        val pairs = mutableListOf<Pair<Node, Node>>(
            YamlCodec.scalar("format") to YamlCodec.intScalar(format),
            YamlCodec.scalar("title") to YamlCodec.scalar(title),
            YamlCodec.scalar("authors") to YamlCodec.sequence(authors.map { YamlCodec.scalar(it) }),
            YamlCodec.scalar("language") to YamlCodec.scalar(language)
        )
        quotes?.let { pairs.add(YamlCodec.scalar("quotes") to YamlCodec.scalar(it.rawValue)) }
        year?.let { pairs.add(YamlCodec.scalar("year") to YamlCodec.intScalar(it)) }
        license?.let { pairs.add(YamlCodec.scalar("license") to YamlCodec.scalar(it)) }
        rights?.let {
            pairs.add(YamlCodec.scalar("rights") to YamlCodec.scalar(it, quoted = !it.contains('\n'), literal = it.contains('\n')))
        }
        cover?.let { pairs.add(YamlCodec.scalar("cover") to YamlCodec.scalar(it)) }
        epubCss?.let { pairs.add(YamlCodec.scalar("epubCSS") to YamlCodec.scalar(it)) }
        factFields?.let { pairs.add(YamlCodec.scalar("factFields") to YamlCodec.sequence(it.map { f -> YamlCodec.scalar(f) })) }
        wordGoal?.let { pairs.add(YamlCodec.scalar("wordGoal") to YamlCodec.intScalar(it)) }
        if (!words.isNullOrEmpty()) {
            pairs.add(YamlCodec.scalar("words") to YamlCodec.sequence(words.map { YamlCodec.scalar(it, quoted = true) }))
        }
        if (front.isNotEmpty()) {
            pairs.add(YamlCodec.scalar("front") to YamlCodec.sequence(front.map(::pageNode)))
        }
        pairs.add(YamlCodec.scalar("structure") to YamlCodec.sequence(structure.map(::structureNode)))
        if (back.isNotEmpty()) {
            pairs.add(YamlCodec.scalar("back") to YamlCodec.sequence(back.map(::pageNode)))
        }
        for (extra in unknown) {
            val node = YamlCodec.composeNode(extra.valueYaml) ?: YamlCodec.scalar(extra.valueYaml)
            pairs.add(YamlCodec.scalar(extra.key) to node)
        }
        return YamlCodec.emit(YamlCodec.mapping(pairs))
    }

    companion object {
        const val FILE_NAME = "manuscript.yaml"
        const val CURRENT_FORMAT = 1
        val DEFAULT_FACT_FIELDS = listOf("Datum", "Uhrzeit", "Ort", "Perspektive")
        const val GITIGNORE = "# Per-device state (cursor, window, display settings)\n.local/\n.DS_Store\n"

        private val KNOWN_KEYS = setOf(
            "format", "title", "authors", "author", "language", "quotes", "year",
            "license", "rights", "cover", "epubCSS", "factFields", "words",
            "wordGoal", "front", "structure", "back"
        )

        data class NewBookRecipe(val manifest: Manifest, val scene: SceneFile, val message: String)

        fun newBook(title: String, author: String, language: String = "de"): NewBookRecipe {
            val scene = SceneFile(id = ZadurId.make())
            val chapter = Chapter(id = ZadurId.make(prefix = "c"), title = "Kapitel 1", sceneIds = listOf(scene.id))
            val manifest = Manifest(
                title = title,
                authors = if (author.isBlank()) emptyList() else listOf(author.trim()),
                language = language,
                year = Year.now().value,
                structure = listOf(StructureNode.ChapterNode(chapter))
            )
            return NewBookRecipe(manifest, scene, "Neues Buch „$title“ angelegt\n\nCrea-Words: 0\n")
        }

        fun listFromCsv(text: String): List<String> =
            text.split(',').map { it.trim() }.filter { it.isNotEmpty() }

        fun sortedWords(words: List<String>): List<String> {
            val collator = Collator.getInstance(Locale.GERMAN).apply { strength = Collator.PRIMARY }
            val seen = LinkedHashSet<String>()
            return words.filter { seen.add(it) }.sortedWith { a, b ->
                val cmp = collator.compare(a, b)
                if (cmp != 0) cmp else a.compareTo(b)
            }
        }

        fun parse(yamlText: String): Manifest {
            val map = YamlCodec.composeMapping(yamlText) ?: throw ManifestException("kein YAML-Objekt")
            val title = map.find("title").asString() ?: throw ManifestException("'title' fehlt")
            val authors = (map.find("authors") ?: map.find("author")).asStringList()
            val language = map.find("language").asString() ?: "de"
            val year = map.find("year").asInt()
            val format = map.find("format").asInt() ?: CURRENT_FORMAT
            val quotes = QuoteStyle.fromRaw(map.find("quotes").asString())
            val cover = map.find("cover").asString()
            val epubCss = map.find("epubCSS").asString()
            val factFields = (map.find("factFields") as? SequenceNode)?.value?.mapNotNull { it.asString() }
            val words = (map.find("words") as? SequenceNode)?.value?.mapNotNull { it.asString() }
            val wordGoal = map.find("wordGoal").asInt()
            val license = map.find("license").asString()?.trim()?.takeIf { it.isNotEmpty() }
            val rights = map.find("rights").asString()
            val rawStructure = (map.find("structure") as? SequenceNode)?.value?.map(::parseNode) ?: emptyList()

            var front = parsePages(map.find("front"))
            var back = parsePages(map.find("back"))

            val storyIds = rawStructure.flatMap {
                when (it) {
                    is StructureNode.ChapterNode -> it.chapter.sceneIds
                    is StructureNode.PartNode -> it.part.chapters.flatMap { c -> c.sceneIds }
                }
            }.toSet()
            front = front.filterNot { it.sceneId in storyIds }
            val frontIds = front.map { it.sceneId }.toSet()
            back = back.filterNot { it.sceneId in storyIds || it.sceneId in frontIds }

            val unknown = YamlCodec.unknownKeys(map, KNOWN_KEYS)

            return Manifest(
                format = format,
                title = title,
                authors = authors,
                language = language,
                quotes = quotes,
                year = year,
                license = license,
                rights = rights,
                cover = cover,
                epubCss = epubCss,
                factFields = factFields,
                words = words,
                wordGoal = wordGoal,
                front = front,
                structure = rawStructure,
                back = back,
                unknown = unknown
            )
        }

        private fun parsePages(node: Node?): List<BookPage> {
            val seq = node as? SequenceNode ?: return emptyList()
            val seen = HashSet<String>()
            return seq.value.mapNotNull { entry ->
                val map = entry as? MappingNode ?: return@mapNotNull null
                val id = map.find("scene").asString() ?: return@mapNotNull null
                if (!seen.add(id)) return@mapNotNull null
                val kind = map.find("page").asString() ?: PageKind.PAGE.rawValue
                BookPage(kind = kind, sceneId = id)
            }
        }

        private fun parseNode(node: Node): StructureNode {
            val map = node as? MappingNode ?: throw ManifestException("Strukturelement ist kein Objekt")
            val partTitle = map.find("part").asString()
            if (partTitle != null) {
                val chapterNodes = (map.find("chapters") as? SequenceNode)?.value?.map { child ->
                    val parsed = parseNode(child)
                    (parsed as? StructureNode.ChapterNode)?.chapter
                        ?: throw ManifestException("Teil '$partTitle' enthält etwas anderes als Kapitel")
                } ?: emptyList()
                return StructureNode.PartNode(
                    Part(
                        id = map.find("id").asString() ?: ZadurId.make(prefix = "p"),
                        title = partTitle,
                        chapters = chapterNodes,
                        facts = map.find("facts").asFacts()
                    )
                )
            }
            val chapterTitle = map.find("chapter").asString()
            if (chapterTitle != null) {
                val scenes = (map.find("scenes") as? SequenceNode)?.value?.mapNotNull { it.asString() } ?: emptyList()
                return StructureNode.ChapterNode(
                    Chapter(
                        id = map.find("id").asString() ?: ZadurId.make(prefix = "c"),
                        title = chapterTitle,
                        sceneIds = scenes,
                        facts = map.find("facts").asFacts()
                    )
                )
            }
            throw ManifestException("Strukturelement ohne 'chapter' oder 'part'")
        }

        private fun pageNode(page: BookPage): Node =
            YamlCodec.strMapping(listOf("page" to YamlCodec.scalar(page.kind), "scene" to YamlCodec.scalar(page.sceneId)))

        private fun structureNode(node: StructureNode): Node = when (node) {
            is StructureNode.ChapterNode -> {
                val c = node.chapter
                val pairs = mutableListOf<Pair<String, Node>>(
                    "chapter" to YamlCodec.scalar(c.title),
                    "id" to YamlCodec.scalar(c.id)
                )
                YamlCodec.factsNode(c.facts)?.let { pairs.add("facts" to it) }
                pairs.add("scenes" to YamlCodec.sequence(c.sceneIds.map { YamlCodec.scalar(it) }))
                YamlCodec.strMapping(pairs)
            }
            is StructureNode.PartNode -> {
                val p = node.part
                val pairs = mutableListOf<Pair<String, Node>>(
                    "part" to YamlCodec.scalar(p.title),
                    "id" to YamlCodec.scalar(p.id)
                )
                YamlCodec.factsNode(p.facts)?.let { pairs.add("facts" to it) }
                pairs.add("chapters" to YamlCodec.sequence(p.chapters.map { structureNode(StructureNode.ChapterNode(it)) }))
                YamlCodec.strMapping(pairs)
            }
        }
    }
}
