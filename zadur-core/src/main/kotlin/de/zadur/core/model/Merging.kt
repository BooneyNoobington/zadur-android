package de.zadur.core.model

/** Three-way manifest merging & conflict models matching ZadurKit/Merging.swift. */
object ManifestMerger {
    fun merge(base: Manifest?, ours: Manifest, theirs: Manifest): Manifest {
        val b = base ?: commonPart(ours, theirs)
        fun <T> pick(bv: T, ov: T, tv: T): T = if (ov == bv) tv else ov

        val mergedWords = mergeList(b.words ?: emptyList(), ours.words ?: emptyList(), theirs.words ?: emptyList())
        fun unknownOf(m: Manifest, key: String): UnknownYamlKey? = m.unknown.firstOrNull { it.key == key }
        val newUnknownKeys = theirs.unknown.map { it.key }.filter { unknownOf(ours, it) == null }
        val mergedUnknown = (ours.unknown.map { it.key } + newUnknownKeys).mapNotNull { key ->
            pick(unknownOf(b, key), unknownOf(ours, key), unknownOf(theirs, key))
        }

        fun nodes(m: Manifest): Map<String, StructureNode> = m.structure.associateBy { it.id }
        val bNodes = nodes(b)
        val oNodes = nodes(ours)
        val tNodes = nodes(theirs)

        fun mergeChapter(bc: Chapter?, oc: Chapter?, tc: Chapter?): Chapter? {
            val any = oc ?: tc ?: return null
            return Chapter(
                id = any.id,
                title = pick(bc?.title ?: any.title, oc?.title ?: any.title, tc?.title ?: any.title),
                sceneIds = mergeList(bc?.sceneIds ?: emptyList(), oc?.sceneIds ?: emptyList(), tc?.sceneIds ?: emptyList()),
                facts = pick(bc?.facts ?: any.facts, oc?.facts ?: any.facts, tc?.facts ?: any.facts)
            )
        }

        val order = mergeList(b.structure.map { it.id }, ours.structure.map { it.id }, theirs.structure.map { it.id })
        val rawStructure = order.mapNotNull { id ->
            val bn = bNodes[id]
            val on = oNodes[id]
            val tn = tNodes[id]
            val partRef = (on as? StructureNode.PartNode)?.part ?: if (on == null) (tn as? StructureNode.PartNode)?.part else null
            if (partRef != null) {
                val bp = (bn as? StructureNode.PartNode)?.part
                val op = (on as? StructureNode.PartNode)?.part
                val tp = (tn as? StructureNode.PartNode)?.part
                val bCh = (bp?.chapters ?: emptyList()).associateBy { it.id }
                val oCh = (op?.chapters ?: emptyList()).associateBy { it.id }
                val tCh = (tp?.chapters ?: emptyList()).associateBy { it.id }
                val chOrder = mergeList(
                    bp?.chapters?.map { it.id } ?: emptyList(),
                    op?.chapters?.map { it.id } ?: emptyList(),
                    tp?.chapters?.map { it.id } ?: emptyList()
                )
                val mergedChapters = chOrder.mapNotNull { cid -> mergeChapter(bCh[cid], oCh[cid], tCh[cid]) }
                StructureNode.PartNode(
                    Part(
                        id = id,
                        title = pick(bp?.title ?: partRef.title, op?.title ?: partRef.title, tp?.title ?: partRef.title),
                        chapters = mergedChapters,
                        facts = pick(bp?.facts ?: partRef.facts, op?.facts ?: partRef.facts, tp?.facts ?: partRef.facts)
                    )
                )
            } else {
                val bc = (bn as? StructureNode.ChapterNode)?.chapter
                val oc = (on as? StructureNode.ChapterNode)?.chapter
                val tc = (tn as? StructureNode.ChapterNode)?.chapter
                mergeChapter(bc, oc, tc)?.let { StructureNode.ChapterNode(it) }
            }
        }

        var result = ours.copy(
            format = maxOf(ours.format, theirs.format),
            title = pick(b.title, ours.title, theirs.title),
            authors = pick(b.authors, ours.authors, theirs.authors),
            language = pick(b.language, ours.language, theirs.language),
            quotes = pick(b.quotes, ours.quotes, theirs.quotes),
            year = pick(b.year, ours.year, theirs.year),
            license = pick(b.license, ours.license, theirs.license),
            rights = pick(b.rights, ours.rights, theirs.rights),
            cover = pick(b.cover, ours.cover, theirs.cover),
            epubCss = pick(b.epubCss, ours.epubCss, theirs.epubCss),
            factFields = pick(b.factFields, ours.factFields, theirs.factFields),
            wordGoal = pick(b.wordGoal, ours.wordGoal, theirs.wordGoal),
            words = if (mergedWords.isEmpty()) null else Manifest.sortedWords(mergedWords),
            unknown = mergedUnknown,
            structure = rawStructure
        )

        // Deduplicate scenes moved to different chapters on both sides
        val seen = HashSet<String>()
        for (ch in result.chapters) {
            val unique = ch.sceneIds.filter { seen.add(it) }
            if (unique != ch.sceneIds) {
                result = result.updateChapter(ch.id) { it.copy(sceneIds = unique) }
            }
        }

        fun mergePages(bp: List<BookPage>, op: List<BookPage>, tp: List<BookPage>): List<BookPage> {
            val bk = bp.associate { it.sceneId to it.kind }
            val ok = op.associate { it.sceneId to it.kind }
            val tk = tp.associate { it.sceneId to it.kind }
            return mergeList(bp.map { it.sceneId }, op.map { it.sceneId }, tp.map { it.sceneId }).mapNotNull { id ->
                val any = ok[id] ?: tk[id] ?: return@mapNotNull null
                BookPage(kind = pick(bk[id] ?: any, ok[id] ?: any, tk[id] ?: any), sceneId = id)
            }
        }

        val mergedFront = mergePages(b.front, ours.front, theirs.front).filter { seen.add(it.sceneId) }
        val mergedBack = mergePages(b.back, ours.back, theirs.back).filter { seen.add(it.sceneId) }
        return result.copy(front = mergedFront, back = mergedBack)
    }

    fun commonPart(a: Manifest, b: Manifest): Manifest {
        fun <T> agreed(x: T, y: T, fallback: T): T = if (x == y) x else fallback
        val bWords = (b.words ?: emptyList()).toSet()
        val bNodes = b.structure.associateBy { it.id }

        fun sharedChapter(c: Chapter): Chapter {
            val other = b.chapterById(c.id) ?: return c
            return Chapter(
                id = c.id,
                title = agreed(c.title, other.title, ""),
                sceneIds = c.sceneIds.filter { it in other.sceneIds },
                facts = agreed(c.facts, other.facts, emptyList())
            )
        }

        val commonStructure = a.structure.filter { it.id in bNodes }.map { node ->
            when (node) {
                is StructureNode.ChapterNode -> StructureNode.ChapterNode(sharedChapter(node.chapter))
                is StructureNode.PartNode -> {
                    val otherPart = (bNodes[node.id] as? StructureNode.PartNode)?.part
                    val chapters = node.part.chapters.filter { b.chapterById(it.id) != null }.map(::sharedChapter)
                    StructureNode.PartNode(
                        Part(
                            id = node.part.id,
                            title = if (otherPart != null) agreed(node.part.title, otherPart.title, "") else node.part.title,
                            chapters = chapters,
                            facts = if (otherPart != null) agreed(node.part.facts, otherPart.facts, emptyList()) else node.part.facts
                        )
                    )
                }
            }
        }

        return a.copy(
            title = agreed(a.title, b.title, ""),
            authors = agreed(a.authors, b.authors, emptyList()),
            language = agreed(a.language, b.language, ""),
            quotes = agreed(a.quotes, b.quotes, null),
            year = agreed(a.year, b.year, null),
            license = agreed(a.license, b.license, null),
            rights = agreed(a.rights, b.rights, null),
            cover = agreed(a.cover, b.cover, null),
            epubCss = agreed(a.epubCss, b.epubCss, null),
            factFields = agreed(a.factFields, b.factFields, null),
            wordGoal = agreed(a.wordGoal, b.wordGoal, null),
            unknown = a.unknown.filter { it in b.unknown },
            front = a.front.filter { it in b.front },
            back = a.back.filter { it in b.back },
            words = a.words?.filter { it in bWords },
            structure = commonStructure
        )
    }

    fun mergeList(base: List<String>, ours: List<String>, theirs: List<String>): List<String> {
        if (ours == base) return theirs
        if (theirs == base) return ours
        val baseSet = base.toSet()
        val theirSet = theirs.toSet()
        val result = ours.filterNot { it in baseSet && it !in theirSet }.toMutableList()
        for ((index, id) in theirs.withIndex()) {
            if (id !in baseSet && id !in result) {
                val pred = theirs.subList(0, index).asReversed().firstOrNull { it in result }
                val pos = pred?.let { result.indexOf(it) + 1 } ?: 0
                result.add(pos, id)
            }
        }
        return result
    }
}

sealed interface ConflictSegment {
    data class Same(val text: String) : ConflictSegment
    data class Conflict(val main: String, val experiment: String) : ConflictSegment

    companion object {
        private enum class ParseState { NORMAL, MAIN, BASE, EXPERIMENT }

        fun parse(text: String): List<ConflictSegment>? {
            val segments = mutableListOf<ConflictSegment>()
            val same = StringBuilder()
            val main = StringBuilder()
            val exp = StringBuilder()
            var state = ParseState.NORMAL
            var found = false
            val lines = text.split('\n')
            for ((index, line) in lines.withIndex()) {
                val full = if (index < lines.lastIndex) "$line\n" else line
                when (state) {
                    ParseState.NORMAL -> {
                        if (line.startsWith("<<<<<<<")) {
                            if (same.isNotEmpty()) {
                                segments.add(Same(same.toString()))
                                same.clear()
                            }
                            state = ParseState.MAIN
                            found = true
                        } else {
                            same.append(full)
                        }
                    }
                    ParseState.MAIN -> when {
                        line.startsWith("|||||||") -> state = ParseState.BASE
                        line == "=======" -> state = ParseState.EXPERIMENT
                        else -> main.append(full)
                    }
                    ParseState.BASE -> {
                        if (line == "=======") state = ParseState.EXPERIMENT
                    }
                    ParseState.EXPERIMENT -> {
                        if (line.startsWith(">>>>>>>")) {
                            segments.add(Conflict(main.toString(), exp.toString()))
                            main.clear()
                            exp.clear()
                            state = ParseState.NORMAL
                        } else {
                            exp.append(full)
                        }
                    }
                }
            }
            if (!found || state != ParseState.NORMAL) return null
            if (same.isNotEmpty()) segments.add(Same(same.toString()))
            return segments
        }
    }
}

data class MergeConflict(val path: String, val kind: Kind) {
    sealed interface Kind {
        data class Text(val segments: List<ConflictSegment>) : Kind
        data object DeletedInMain : Kind
        data object DeletedInExperiment : Kind
        data object Whole : Kind
    }

    val sceneId: String?
        get() = if (path.startsWith("${SceneFile.FOLDER}/") && path.endsWith(".md")) {
            path.removePrefix("${SceneFile.FOLDER}/").removeSuffix(".md")
        } else null
}

sealed interface ConflictResolution {
    data class Text(val text: String) : ConflictResolution
    data object Keep : ConflictResolution
    data object Delete : ConflictResolution
    data object Main : ConflictResolution
    data object Experiment : ConflictResolution
}

data class MergeDecisions(
    val passages: Map<String, Map<Int, Choice>> = emptyMap(),
    val wholeFile: Map<String, ConflictResolution> = emptyMap()
) {
    sealed interface Choice {
        data object Main : Choice
        data object Experiment : Choice
        data object Both : Choice
        data class Custom(val text: String) : Choice
    }

    fun choosePassage(path: String, index: Int, choice: Choice): MergeDecisions {
        val current = passages[path]?.toMutableMap() ?: mutableMapOf()
        current[index] = choice
        return copy(passages = passages + (path to current))
    }

    fun chooseWholeFile(path: String, resolution: ConflictResolution): MergeDecisions =
        copy(wholeFile = wholeFile + (path to resolution))

    fun isResolved(conflict: MergeConflict): Boolean = when (val k = conflict.kind) {
        is MergeConflict.Kind.Text -> k.segments.withIndex()
            .filter { it.value is ConflictSegment.Conflict }
            .all { passages[conflict.path]?.get(it.index) != null }
        else -> wholeFile[conflict.path] != null
    }

    fun resolution(conflict: MergeConflict): ConflictResolution? = when (val k = conflict.kind) {
        is MergeConflict.Kind.Text -> {
            if (!isResolved(conflict)) null
            else {
                val resolved = buildString {
                    k.segments.forEachIndexed { idx, seg ->
                        when (seg) {
                            is ConflictSegment.Same -> append(seg.text)
                            is ConflictSegment.Conflict -> {
                                when (val c = passages[conflict.path]?.get(idx)) {
                                    Choice.Main, null -> append(seg.main)
                                    Choice.Experiment -> append(seg.experiment)
                                    Choice.Both -> {
                                        append(seg.main)
                                        append(if (seg.main.endsWith("\n")) "\n" else "\n\n")
                                        append(seg.experiment)
                                    }
                                    is Choice.Custom -> {
                                        append(c.text)
                                        if (!c.text.endsWith("\n")) append('\n')
                                    }
                                }
                            }
                        }
                    }
                }
                ConflictResolution.Text(resolved)
            }
        }
        else -> wholeFile[conflict.path]
    }
}
