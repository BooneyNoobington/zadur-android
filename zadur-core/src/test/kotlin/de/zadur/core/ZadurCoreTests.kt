package de.zadur.core

import de.zadur.core.backup.Backup
import de.zadur.core.backup.BookCopy
import de.zadur.core.crypto.BookSigners
import de.zadur.core.crypto.DetachedSignature
import de.zadur.core.crypto.Proof
import de.zadur.core.crypto.SignatureInfo
import de.zadur.core.crypto.SshSignature
import de.zadur.core.crypto.SshSigner
import de.zadur.core.export.BookContent
import de.zadur.core.export.BookExport
import de.zadur.core.export.ExportFormat
import de.zadur.core.export.ExportOptions
import de.zadur.core.export.ExportStamp
import de.zadur.core.git.BookVersions
import de.zadur.core.git.GitAuthor
import de.zadur.core.git.JGitEngine
import de.zadur.core.git.MobileBook
import de.zadur.core.git.SampleBook
import de.zadur.core.git.VersionMessage
import de.zadur.core.model.BookPage
import de.zadur.core.model.BookSearch
import de.zadur.core.model.ConflictSegment
import de.zadur.core.model.CriticMarkup
import de.zadur.core.model.ExportQuotes
import de.zadur.core.model.Fact
import de.zadur.core.model.Manifest
import de.zadur.core.model.ManifestMerger
import de.zadur.core.model.MergeConflict
import de.zadur.core.model.MergeDecisions
import de.zadur.core.model.NoteItem
import de.zadur.core.model.PageKind
import de.zadur.core.model.PassageFinder
import de.zadur.core.model.QuoteStyle
import de.zadur.core.model.SceneFile
import de.zadur.core.model.SceneStatus
import de.zadur.core.model.SpellingRules
import de.zadur.core.model.StoryTime
import de.zadur.core.model.Typography
import de.zadur.core.model.WordDiff
import de.zadur.core.model.WordDocument
import de.zadur.core.model.timeline
import kotlinx.coroutines.runBlocking
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.io.File
import java.time.Instant
import java.util.zip.ZipEntry
import java.util.zip.ZipFile

class ZadurCoreTests {

    @Test
    fun manifestYamlRoundTripPreservesUnknownKeysAndPages() {
        val raw = """
            format: 1
            title: Mein Roman
            authors:
              - Erika Muster
            language: de
            quotes: guillemets
            year: 2026
            license: CC-BY-SA-4.0
            wordGoal: 60000
            words:
              - "Seehaus"
            front:
              - page: dedication
                scene: ded001
            structure:
              - chapter: Kapitel 1
                id: c00001
                facts:
                  "Datum": "14.7.1998"
                scenes:
                  - s00001
            futureFeature: 42
        """.trimIndent() + "\n"

        val parsed = Manifest.parse(raw)
        assertEquals("Mein Roman", parsed.title)
        assertEquals(listOf("Erika Muster"), parsed.authors)
        assertEquals(QuoteStyle.GUILLEMETS, parsed.quotes)
        assertEquals(60000, parsed.wordGoal)
        assertEquals(1, parsed.front.size)
        assertEquals(PageKind.DEDICATION, parsed.front.first().pageKind)
        assertEquals(1, parsed.unknown.size)
        assertEquals("futureFeature", parsed.unknown.first().key)

        val reparsed = Manifest.parse(parsed.yaml())
        assertEquals(parsed, reparsed)
    }

    @Test
    fun sceneFilePreservesRawFrontMatterBytes() {
        val raw = "---\ntitle: Am Steg\ncustom_key:   keep-me\n---\nHallo Welt.\n"
        val scene = SceneFile.parse("abc123", raw)
        assertEquals("Am Steg", scene.title)
        assertEquals("Hallo Welt.\n", scene.body)
        assertEquals(raw, scene.serialized())

        val bodyEdited = scene.withBody("Neuer Text.\n")
        assertTrue(bodyEdited.serialized().startsWith("---\ntitle: Am Steg\ncustom_key:   keep-me\n---\n"))
    }

    @Test
    fun typographyQuotesAndDashes() {
        val guillemets = Typography.quotes("Er sagte: \"Hallo 'Welt' -- geht's?\"", QuoteStyle.GUILLEMETS)
        assertEquals("Er sagte: »Hallo ›Welt‹ -- geht’s?«", guillemets)
        val dashes = Typography.apply("\"Ja\" -- rief sie...", ExportQuotes.DE)
        assertEquals("„Ja“ – rief sie…", dashes)
    }

    @Test
    fun criticMarkupAndSpellingRules() {
        val body = "Hallo {==Welt==}{>>@Gisela: Schön!<<} und {>>TODO: Prüfen<<} Gabriela's Buch."
        val notes = CriticMarkup.notes(body, "s1", "Szene 1")
        assertEquals(2, notes.size)
        assertEquals(NoteItem.Kind.COMMENT, notes[0].kind)
        assertEquals("Gisela", notes[0].author)
        assertEquals("Welt", notes[0].highlighted)
        assertEquals(NoteItem.Kind.TODO, notes[1].kind)

        val removed = CriticMarkup.removing(notes[0], body)
        assertEquals("Hallo Welt und {>>TODO: Prüfen<<} Gabriela's Buch.", removed)

        val hints = SpellingRules.apostropheHints(
            text = body,
            language = "de",
            names = setOf("Gabriela"),
            allowed = emptySet()
        )
        assertEquals(1, hints.size)
        assertEquals("Gabrielas", hints[0].suggestion)
    }

    @Test
    fun timelineDetectsFlashbacks() {
        val t1 = StoryTime.parse("14.7.1998", "10:15")
        val t2 = StoryTime.parse("Sommer 1978")
        assertNotNull(t1)
        assertNotNull(t2)
        assertTrue(t2!! < t1!!)
    }

    @Test
    fun wordDiffAndPassageFinder() {
        val diff = WordDiff.diff("Der alte Bus hielt.", "Der rote Bus hielt an.")
        val summary = WordDiff.summary(diff)
        assertEquals(2, summary.insertedWords)
        assertEquals(1, summary.removedWords)

        val prose = "Er sagte: »Heute *Nacht* wird es laut«, und ging."
        val found = PassageFinder.find("Heute Nacht wird es laut", prose)
        assertNotNull(found)
        assertTrue(prose.substring(found!!.from, found.to).contains("Nacht"))
    }

    @Test
    fun fullBookLifecycleSigningSnapshotsMergeBackupAndExport(@TempDir tempDir: File) = runBlocking {
        val signer = SshSigner(SshSigner.generateSeed(), "Zadur – Android Test")
        val bookDir = File(tempDir, "ein-sommer-am-see.crea")

        val book = SampleBook.create(
            bookDir = bookDir,
            authorProvider = { GitAuthor("Erika Muster", "erika@example.de") },
            signerProvider = { signer }
        )

        book.use { b ->
            // Verify manifest, wiki, timeline, stats, milestones, experiments
            assertEquals("Ein Sommer am See", b.manifest.title)
            assertEquals(2, b.manifest.chapters.size)
            assertEquals(4, b.manifest.sceneIds.size)
            assertEquals(2, b.wiki.entries().size)

            val timeline = b.manifest.timeline { b.readScene(it) }
            assertEquals(4, timeline.size)
            assertTrue(timeline[1].isFlashback) // Sommer 1978 after 14.7.1998

            val milestones = b.versions.milestones()
            assertTrue(milestones.any { it.name == "Erste Fassung" })

            val experiments = b.versions.experiments()
            assertEquals(1, experiments.size)
            assertEquals("Anderes Ende", experiments[0].name)

            // Verify Ed25519 commit signature!
            val head = b.engine.resolve("HEAD")!!
            val knownKeys = b.signers.all().map { it.key }
            assertEquals(1, knownKeys.size)
            val sigs = b.engine.signatures(listOf(head), knownKeys)
            assertEquals(SignatureInfo.State.GOOD, sigs[head]?.state)

            // Verify snapshots do not dirty working tree/HEAD and appear in scene history
            val firstSceneId = b.manifest.sceneIds.first()
            val origScene = b.readScene(firstSceneId)
            b.writeSceneBody(firstSceneId, origScene.body + "\nNoch ein ungespeicherter Satz.\n")
            val snapCommit = b.versions.snapshot("android-test-device", "Erika Muster")
            assertNotNull(snapCommit)
            val history = b.versions.history(firstSceneId, device = "android-test-device")
            assertTrue(history.first().isSnapshot)
            assertTrue(history.any { !it.isSnapshot })
            b.saveVersion(activeMinutes = 3)

            // Verify stats
            val stats = b.versions.writingStats(null)
            assertTrue(stats.progress.isNotEmpty())
            assertTrue(stats.days.isNotEmpty())
            assertTrue(stats.streak() >= 1)

            // Verify search
            val texts = b.manifest.textIds.map { it to b.readScene(it).body }
            val search = BookSearch.search("Lene", caseSensitive = false, texts = texts)
            assertTrue(search.matches.size >= 4)

            // Verify in-memory 3-way merge with conflict against experiment "Anderes Ende"
            val nightId = b.manifest.sceneIds.last()
            val night = b.readScene(nightId)
            b.writeScene(night.withBody(night.body.replace("Jemand klopfte an die Tür.", "Ein Schritt knarrte auf der Veranda.")))
            b.saveVersion(activeMinutes = 2)

            val expBranch = experiments.first().branch
            val merge = b.engine.inMemoryMerge("HEAD", "refs/heads/$expBranch", "Hauptfassung", "Anderes Ende")
            assertTrue(merge.hasConflicts)
            assertEquals(1, merge.conflicts.size)
            val conflict = merge.conflicts.first()
            assertTrue(conflict.kind is MergeConflict.Kind.Text)
            val textKind = conflict.kind as MergeConflict.Kind.Text
            val conflictIdx = textKind.segments.indexOfFirst { it is ConflictSegment.Conflict }
            assertTrue(conflictIdx >= 0)

            val decisions = MergeDecisions().choosePassage(conflict.path, conflictIdx, MergeDecisions.Choice.Experiment)
            val mergeCommit = b.engine.applyResolvedMerge(
                merge = merge,
                decisions = decisions,
                commitMessageBuilder = { words -> VersionMessage.adopted("Anderes Ende", expBranch, experiments.first().tip, words) },
                fallbackName = "Erika Muster"
            )
            assertNotNull(mergeCommit)
            assertTrue(b.readScene(nightId).body.contains("Das Gewitter zog weiter"))
            assertNull(b.engine.integrityProblem())

            // Verify Proof package generation
            val proofDir = File(tempDir, "Nachweis-Test")
            val proofSigner = Proof.Signer("Android-Schlüssel") { file ->
                val sig = signer.sign(file.readBytes(), DetachedSignature.NAMESPACE).toByteArray(Charsets.UTF_8)
                DetachedSignature.ssh(sig, file.name, signer.publicKey)
            }
            Proof.writeVersion(
                commit = mergeCommit,
                book = Proof.Source(b.manifest.title, b.manifest.authors, b.stamps()),
                stamps = emptyList(),
                signing = proofSigner,
                versionSignature = b.engine.signatures(listOf(mergeCommit), knownKeys)[mergeCommit],
                folder = proofDir
            )
            assertTrue(File(proofDir, "Beleg.txt").isFile)
            assertTrue(File(proofDir, "LIESMICH.txt").isFile)
            assertTrue(File(proofDir, "Beleg.txt.sig").isFile)
            assertTrue(File(proofDir, "Buch/manuscript.yaml").isFile)

            // Verify exports: Markdown, EPUB 3, Word (.docx) with comments round-trip!
            val stamp = ExportStamp(mergeCommit, Instant.now(), BookVersions.MAIN_VERSION_NAME, b.totalWords())
            val content = BookContent(b.manifest, b.bookDir) { b.readScene(it) }

            val mdOut = File(tempDir, "book.md")
            BookExport.write(content, ExportOptions(ExportFormat.MARKDOWN), stamp, mdOut)
            assertTrue(mdOut.readText().contains("Ankunft"))

            val epubOut = File(tempDir, "book.epub")
            BookExport.write(content, ExportOptions(ExportFormat.EPUB), stamp, epubOut)
            ZipFile(epubOut).use { zf ->
                val firstEntry = zf.entries().nextElement()
                assertEquals("mimetype", firstEntry.name)
                assertEquals(ZipEntry.STORED, firstEntry.method)
                assertNotNull(zf.getEntry("EPUB/content.opf"))
                assertNotNull(zf.getEntry("EPUB/nav.xhtml"))
            }

            val docxOut = File(tempDir, "book.docx")
            BookExport.write(
                content,
                ExportOptions(ExportFormat.DOCX, ExportQuotes.GUILLEMETS, commentsAsAnnotations = true, sceneTitles = true),
                stamp,
                docxOut
            )
            val roundTrippedComments = WordDocument.comments(docxOut)
            assertEquals(2, roundTrippedComments.size)
            assertTrue(roundTrippedComments.any { it.comment.text.contains("Geräusch vom Wasser") })
            assertTrue(roundTrippedComments.any { it.comment.text.contains("TODO:") })
        }

        // Verify Backup pack -> unpack & BookCopy
        val packedZip = Backup.pack(bookDir, tempDir)
        val libraryRestoreDir = File(tempDir, "restored-lib")
        val restoredDir = Backup.unpack(packedZip, libraryRestoreDir, tempDir)
        assertTrue(File(restoredDir, Manifest.FILE_NAME).isFile)
        val copiedDir = BookCopy.copy(bookDir, libraryRestoreDir, "Sommer Kopie", disconnectServer = true)
        assertTrue(File(copiedDir, Manifest.FILE_NAME).isFile)
    }
}
