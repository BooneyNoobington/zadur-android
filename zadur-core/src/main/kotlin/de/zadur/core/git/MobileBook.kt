package de.zadur.core.git

import de.zadur.core.crypto.BookSigners
import de.zadur.core.crypto.BookStamps
import de.zadur.core.crypto.SshSigner
import de.zadur.core.model.BookPage
import de.zadur.core.model.Chapter
import de.zadur.core.model.Fact
import de.zadur.core.model.FeedbackFolder
import de.zadur.core.model.Manifest
import de.zadur.core.model.PageKind
import de.zadur.core.model.SceneFile
import de.zadur.core.model.SceneStatus
import de.zadur.core.model.Slug
import de.zadur.core.model.TextStats
import de.zadur.core.model.WikiFolder
import de.zadur.core.model.WikiKind
import java.io.Closeable
import java.io.File
import java.time.Instant

/** Summary of a local book on the shelf. */
data class LocalBookSummary(
    val dir: File,
    val title: String,
    val authors: List<String>,
    val coverFile: File?,
    val coverLastModified: Long?,
    val hasServer: Boolean,
    val serverAddress: String?
) {
    val folderName: String get() = dir.nameWithoutExtension
}

/** High-level Zadur book handle backed by JGitEngine (parallels ZadurMobile's MobileBook). */
class MobileBook(
    val bookDir: File,
    val engine: JGitEngine
) : Closeable {

    val versions: BookVersions = BookVersions(engine)
    val wiki: WikiFolder = WikiFolder(bookDir)
    val feedback: FeedbackFolder = FeedbackFolder(bookDir)
    val signers: BookSigners = BookSigners(bookDir)

    val manifestFile: File get() = File(bookDir, Manifest.FILE_NAME)
    val scenesDir: File get() = File(bookDir, SceneFile.FOLDER)

    var manifest: Manifest = loadManifest()
        private set

    fun reloadManifest(): Manifest {
        manifest = loadManifest()
        return manifest
    }

    private fun loadManifest(): Manifest =
        Manifest.parse(manifestFile.readText(Charsets.UTF_8))

    fun writeManifest(updated: Manifest) {
        manifest = updated
        val target = manifestFile
        val tmp = File(bookDir, ".manuscript.yaml.tmp")
        tmp.writeText(updated.yaml(), Charsets.UTF_8)
        if (!tmp.renameTo(target)) {
            target.writeText(updated.yaml(), Charsets.UTF_8)
            tmp.delete()
        }
    }

    fun updateManifest(transform: (Manifest) -> Manifest): Manifest {
        val next = transform(loadManifest())
        writeManifest(next)
        return next
    }

    fun sceneFile(id: String): File = File(scenesDir, "$id.md")

    fun readScene(id: String): SceneFile {
        val f = sceneFile(id)
        if (!f.isFile) return SceneFile(id = id)
        return SceneFile.parse(id, f.readText(Charsets.UTF_8))
    }

    fun writeScene(scene: SceneFile) {
        scenesDir.mkdirs()
        val target = sceneFile(scene.id)
        val bytes = scene.serialized().toByteArray(Charsets.UTF_8)
        if (target.isFile && target.readBytes().contentEquals(bytes)) return
        val tmp = File(scenesDir, ".${scene.id}.md.tmp")
        tmp.writeBytes(bytes)
        if (!tmp.renameTo(target)) {
            target.writeBytes(bytes)
            tmp.delete()
        }
    }

    /** Writes only the scene's body, re-reading front matter from disk so metadata edits are never clobbered. */
    fun writeSceneBody(id: String, body: String) {
        val f = sceneFile(id)
        if (!f.isFile) return
        val current = SceneFile.parse(id, f.readText(Charsets.UTF_8))
        if (current.body == body) return
        writeScene(current.withBody(body))
    }

    fun unplacedSceneIds(): List<String> {
        val placed = manifest.textIds.toSet()
        val files = scenesDir.listFiles()?.filter { it.isFile && it.name.endsWith(".md") } ?: return emptyList()
        return files.map { it.name.dropLast(3) }.filterNot { it in placed }.sorted()
    }

    fun totalWords(): Int = manifest.sceneIds.sumOf { id ->
        TextStats.words(readScene(id).body)
    }

    fun addScene(chapterId: String, afterSceneId: String? = null, title: String? = null): SceneFile {
        val id = manifest.newSceneId(unplacedSceneIds())
        val scene = SceneFile(id = id, body = "", title = title)
        writeScene(scene)
        updateManifest { it.insertScene(id, chapterId, afterSceneId) }
        return scene
    }

    fun addChapter(title: String? = null, afterChapterId: String? = null): Chapter {
        val m = loadManifest()
        val sceneId = m.newSceneId(unplacedSceneIds())
        val scene = SceneFile(id = sceneId)
        writeScene(scene)
        val chapter = Chapter(id = m.newChapterId(), title = title?.takeIf { it.isNotBlank() } ?: m.newChapterTitle, sceneIds = listOf(sceneId))
        updateManifest { it.insertChapter(chapter, afterChapterId) }
        return chapter
    }

    fun addPage(kind: PageKind): BookPage {
        val m = loadManifest()
        val id = m.newSceneId(unplacedSceneIds())
        val title = kind.title(m.language)
        writeScene(SceneFile(id = id, body = "", title = title))
        val page = BookPage(kind, id)
        updateManifest { it.insertPage(page) }
        return page
    }

    fun deleteScene(id: String) {
        updateManifest { it.removeScene(id) }
        sceneFile(id).delete()
    }

    fun stamps(): BookStamps =
        BookStamps(engine, bookDir, manifest.authors.firstOrNull()?.takeIf { it.isNotBlank() } ?: "Zadur")

    suspend fun saveVersion(
        activeMinutes: Int? = null,
        customSubject: String? = null,
        extraTrailers: List<String> = emptyList(),
        fallbackName: String? = null
    ): String? {
        val signer = engine.signerProvider()
        if (signer != null) {
            signers.add(signer.publicKey, signer.publicKey.comment)
        }
        val changed = engine.changedPaths()
        if (changed.isEmpty()) return null
        val m = reloadManifest()
        val compared = VersionMessage.comparedPaths(changed)
        val before = LinkedHashMap<String, ByteArray>()
        for (p in compared) {
            engine.show(p, "HEAD")?.let { before[p] = it }
        }
        val msg = VersionMessage.build(
            changed = changed,
            manifest = m,
            before = before,
            scene = { id -> if (sceneFile(id).isFile) readScene(id) else null },
            totalWords = totalWords(),
            activeMinutes = activeMinutes,
            customSubject = customSubject,
            extraTrailers = extraTrailers
        )
        val fb = fallbackName ?: m.authors.firstOrNull() ?: "Zadur"
        return engine.stageAndCommit(msg.text, fb)
    }

    override fun close() {
        engine.close()
    }

    companion object {
        suspend fun create(
            bookDir: File,
            title: String,
            author: String,
            language: String = "de",
            authorProvider: () -> GitAuthor? = { null },
            signerProvider: () -> SshSigner? = { null }
        ): MobileBook {
            val recipe = Manifest.newBook(title, author, language)
            val engine = JGitEngine.init(bookDir).apply {
                this.authorProvider = authorProvider
                this.signerProvider = signerProvider
            }
            File(bookDir, ".gitignore").writeText(Manifest.GITIGNORE, Charsets.UTF_8)
            File(bookDir, Manifest.FILE_NAME).writeText(recipe.manifest.yaml(), Charsets.UTF_8)
            val scenesDir = File(bookDir, SceneFile.FOLDER).apply { mkdirs() }
            File(scenesDir, "${recipe.scene.id}.md").writeText(recipe.scene.serialized(), Charsets.UTF_8)
            signerProvider()?.let { BookSigners(bookDir).add(it.publicKey, it.publicKey.comment) }
            engine.stageAndCommit(recipe.message, author.ifBlank { "Zadur" })
            return MobileBook(bookDir, engine)
        }

        fun open(
            bookDir: File,
            authorProvider: () -> GitAuthor? = { null },
            signerProvider: () -> SshSigner? = { null }
        ): MobileBook {
            val engine = JGitEngine.open(bookDir).apply {
                this.authorProvider = authorProvider
                this.signerProvider = signerProvider
            }
            return MobileBook(bookDir, engine)
        }

        fun scanLibrary(libraryDir: File): List<LocalBookSummary> {
            val dirs = libraryDir.listFiles()?.filter { dir ->
                dir.isDirectory &&
                    !dir.name.startsWith(".") &&
                    (dir.extension.lowercase() in setOf("crea", "stet") || File(dir, Manifest.FILE_NAME).isFile) &&
                    File(dir, Manifest.FILE_NAME).isFile
            } ?: return emptyList()

            return dirs.mapNotNull { dir ->
                val manifest = try {
                    Manifest.parse(File(dir, Manifest.FILE_NAME).readText(Charsets.UTF_8))
                } catch (_: Exception) {
                    null
                }
                val coverFile = manifest?.cover?.let { File(dir, it) }?.takeIf { it.isFile }
                val remoteUrl = try {
                    val cfg = org.eclipse.jgit.storage.file.FileBasedConfig(File(File(dir, ".git"), "config"), org.eclipse.jgit.util.FS.DETECTED)
                    cfg.load()
                    cfg.getString("remote", "origin", "url")
                } catch (_: Exception) {
                    null
                }
                LocalBookSummary(
                    dir = dir,
                    title = manifest?.title ?: dir.nameWithoutExtension,
                    authors = manifest?.authors ?: emptyList(),
                    coverFile = coverFile,
                    coverLastModified = coverFile?.lastModified(),
                    hasServer = !remoteUrl.isNullOrBlank(),
                    serverAddress = remoteUrl
                )
            }.sortedBy { it.title.lowercase() }
        }

        fun uniqueBookDir(libraryDir: File, title: String): File {
            libraryDir.mkdirs()
            val slug = Slug.make(title)
            var candidate = File(libraryDir, "$slug.crea")
            var counter = 2
            while (candidate.exists()) {
                candidate = File(libraryDir, "$slug-$counter.crea")
                counter++
            }
            return candidate
        }
    }
}

/** Creates the official Zadur sample book "Ein Sommer am See" matching upstream SampleBook.swift. */
object SampleBook {
    const val TITLE = "Ein Sommer am See"

    suspend fun create(
        bookDir: File,
        authorProvider: () -> GitAuthor? = { GitAuthor("Zadur", "zadur@local") },
        signerProvider: () -> SshSigner? = { null }
    ): MobileBook {
        val book = MobileBook.create(bookDir, TITLE, "Zadur", "de", authorProvider, signerProvider)
        val firstChapter = book.manifest.chapters.first()
        book.updateManifest { m -> m.updateChapter(firstChapter.id) { it.copy(title = "Ankunft") } }

        val arrivalId = book.manifest.sceneIds.first()
        write(
            book, arrivalId, "Am Steg", SceneStatus.REVISED,
            listOf(Fact("Datum", "14.7.1998"), Fact("Uhrzeit", "10:15"), Fact("Ort", "Steg")),
            """
            Der Bus hielt nur einmal am Tag am See, und Lene war die Einzige, die ausstieg. Sie stellte den Koffer auf den Steg und sah zum Seehaus hinüber. Die Fensterläden waren geschlossen, wie damals.

            Im Schilf rief ein Vogel.{>>Vielleicht noch ein Geräusch vom Wasser? Es ist sehr still hier.<<} Lene kannte den Ruf, aber nicht den Namen.

            """.trimIndent()
        )

        val past = book.addScene(firstChapter.id, afterSceneId = arrivalId)
        write(
            book, past.id, "Damals", SceneStatus.DONE,
            listOf(Fact("Datum", "Sommer 1978"), Fact("Ort", "[[Seehaus]]")),
            """
            Der Vater hatte das Boot jedes Frühjahr selbst gestrichen, jedes Mal in einer anderen Farbe. In dem Sommer, in dem Lene sieben wurde, war es gelb, und sie durfte zum ersten Mal allein hinausrudern. Auf die Ruderbank hatte er mit Bleistift geschrieben:

            > Für Lene, die *Kapitänin*. Vor dem Gewitter bist du zurück.

            """.trimIndent()
        )

        val storm = book.addChapter("Gewitter", afterChapterId = firstChapter.id)
        val warningId = storm.sceneIds.first()
        write(
            book, warningId, "Die Warnung", SceneStatus.DRAFT,
            listOf(Fact("Datum", "14.7.1998"), Fact("Uhrzeit", "16:00"), Fact("Ort", "Steg")),
            """
            Am Nachmittag kam der Fischer vorbei und zeigte zum Himmel. »Heute Nacht wird es laut«, sagte er. »Schließ die Läden.«

            Lene lachte, aber am Abend zog sie die Läden trotzdem zu.{>>TODO: Einen Namen für den Fischer finden.<<}

            """.trimIndent()
        )

        val night = book.addScene(storm.id, afterSceneId = warningId)
        write(
            book, night.id, "Nacht im Seehaus", SceneStatus.DRAFT,
            listOf(Fact("Datum", "14.7.1998"), Fact("Uhrzeit", "23:30"), Fact("Ort", "[[Seehaus]]")),
            """
            Der Donner kam über das Wasser wie ein schwerer Wagen. Lene saß im Dunkeln und zählte die Sekunden zwischen Blitz und Knall, so wie es ihr der Vater beigebracht hatte.

            Bei drei hörte sie auf zu zählen. Jemand klopfte an die Tür.

            """.trimIndent()
        )

        val lene = book.wiki.create("Lene", WikiKind.CHARACTER).copy(
            facts = listOf(Fact("Alter", "34"), Fact("Beruf", "Fotografin"), Fact("Zuhause", "[[Seehaus]]")),
            body = "Kommt nach zwanzig Jahren zurück an den See. Fotografiert lieber, als dass sie redet.\n"
        )
        book.wiki.save(lene)

        val house = book.wiki.create("Seehaus", WikiKind.PLACE).copy(
            facts = listOf(Fact("Lage", "Ostufer, am Ende des Stegs")),
            body = "Das Ferienhaus der Familie. Seit dem Tod des Vaters steht es leer.\n"
        )
        book.wiki.save(house)

        book.saveVersion(activeMinutes = 25, customSubject = "Erste Fassung aller Szenen")

        val updatedArrival = book.readScene(arrivalId)
        book.writeScene(
            updatedArrival.withBody(
                updatedArrival.body + "Sie nahm den Schlüssel aus der Jackentasche. Er war kleiner, als sie ihn in Erinnerung hatte.\n"
            )
        )
        book.saveVersion(activeMinutes = 8)
        book.versions.setMilestone(
            name = "Erste Fassung",
            note = "Zum Ausprobieren: Diese Markierung steht im Verlauf.",
            fallbackName = "Zadur",
            save = { book.saveVersion() }
        )

        val main = book.versions.currentBranch()
        book.versions.startExperiment("Anderes Ende", carryChanges = false) { book.saveVersion() }
        val ending = book.readScene(night.id)
        book.writeScene(
            ending.withBody(ending.body.replace("Jemand klopfte an die Tür.", "Das Gewitter zog weiter, und mit ihm die Angst."))
        )
        book.saveVersion(activeMinutes = 6)
        book.versions.switchTo(main) { book.saveVersion() }
        book.reloadManifest()
        return book
    }

    private fun write(book: MobileBook, id: String, title: String, status: SceneStatus, facts: List<Fact>, body: String) {
        val scene = book.readScene(id)
            .withTitle(title)
            .withStatus(status)
            .withFacts(facts)
            .withBody(body)
        book.writeScene(scene)
    }
}
