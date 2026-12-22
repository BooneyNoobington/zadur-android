package de.zadur.core.crypto

import java.io.ByteArrayInputStream
import java.io.File
import java.security.cert.CertificateFactory
import java.security.cert.X509Certificate
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale

/** Builds standalone verifiable authorship proof packages (`Nachweis`). */
object Proof {
    data class Source(
        val title: String,
        val authors: List<String>,
        val stamps: BookStamps
    )

    data class Signer(
        val label: String,
        val sign: suspend (File) -> DetachedSignature
    )

    private data class StampFile(
        val record: StampRecord,
        val file: String,
        val certificates: String,
        val verification: TimestampVerification?,
        val rootName: String?,
        val rootFingerprint: String?
    )

    suspend fun writeVersion(
        commit: String,
        book: Source,
        stamps: List<StampRecord>,
        signing: Signer?,
        versionSignature: SignatureInfo?,
        folder: File,
        anchors: List<X509Certificate>? = null
    ): File {
        val versionStamps = stamps.filter { it.kind == StampRecord.Kind.VERSION }
        var receipt = book.stamps.receipt(commit)
        if (versionStamps.none { it.digest.contentEquals(receipt.digest) }) {
            val legacy = book.stamps.receipt(commit, Receipt.LEGACY_HEADER)
            if (versionStamps.any { it.digest.contentEquals(legacy.digest) }) receipt = legacy
        }
        val matchingStamps = versionStamps.filter { it.digest.contentEquals(receipt.digest) }
        val buchDir = File(folder, "Buch").apply { mkdirs() }
        book.stamps.writeFiles(receipt.commit, buchDir)
        val receiptFile = File(folder, "Beleg.txt").apply { writeBytes(receipt.data) }

        val date = try {
            book.stamps.engine.log(receipt.commit, limit = 1).firstOrNull()?.date
        } catch (_: Exception) {
            null
        }
        val stampLines = writeStamps(matchingStamps, folder, anchors)
        val signature = signFile(receiptFile, signing, folder)

        val sb = StringBuilder()
        sb.append(heading("Nachweis für „${book.title}“", '='))
        if (book.authors.isNotEmpty()) sb.append("von ${book.authors.joinToString(", ")}\n")
        sb.append("Version vom ${date?.let(::longDate) ?: "?"} · erstellt mit Zadur am ${longDate(Instant.now())}\n\n")
        sb.append(heading("Was dieser Nachweis belegt", '-'))
        sb.append(
            """
            Der Ordner „Buch“ enthält alle Dateien des Buchs in genau dieser Version: den Text aller
            Szenen (Ordner „scenes“), den Aufbau (manuscript.yaml) und alles Weitere. Die Datei
            „Beleg.txt“ listet jede dieser Dateien mit ihrer SHA-256-Prüfsumme auf, einem digitalen
            Fingerabdruck: Ändert sich auch nur ein Zeichen, ändert sich die Prüfsumme.


            """.trimIndent()
        )
        sb.append(stampParagraph(stampLines, "diesen Beleg"))
        if (signature != null && signing != null) {
            sb.append("Außerdem ist „Beleg.txt“ signiert (${signing.label}). Die Signatur zeigt, dass der Nachweis\nvon der Person stammt, die diesen Schlüssel besitzt.\n\n")
        }
        sb.append(heading("So prüfen Sie den Nachweis", '-'))
        sb.append(HOW_TO)
        sb.append(
            """
            1. Die Dateien passen zum Beleg:
                 cd Buch && shasum -a 256 -c ../Beleg.txt; cd ..
               Jede Datei muss mit „OK“ gemeldet werden. Die Warnung über „improperly formatted“
               Zeilen betrifft nur die drei Kopfzeilen des Belegs und ist normal.


            """.trimIndent()
        )
        sb.append(checkSteps(stampLines, "Beleg.txt", 2))
        if (signature != null) {
            sb.append("${if (stampLines.isEmpty()) 2 else 3}. ${signature.instructions}\n\n")
        }
        sb.append(heading("Technische Angaben", '-'))
        sb.append("Version (git-Commit): ${receipt.commit}\nSHA-256 von Beleg.txt: ${receipt.digest.toHex()}\n")
        if (versionSignature != null && versionSignature.isSigned) {
            sb.append("Im Verlauf des Buchs ist diese Version selbst signiert (${describe(versionSignature)}, Schlüssel ${versionSignature.key}).\n")
        }
        sb.append(technicalStamps(stampLines))
        File(folder, "LIESMICH.txt").writeText(sb.toString(), Charsets.UTF_8)
        return folder
    }

    suspend fun writeFile(
        file: File,
        book: Source,
        stamps: List<StampRecord>,
        signing: Signer?,
        folder: File,
        anchors: List<X509Certificate>? = null
    ): File {
        val digest = file.readBytes().sha256()
        val matching = stamps.filter { it.digest.contentEquals(digest) }
        folder.mkdirs()
        val copy = File(folder, file.name)
        file.copyTo(copy, overwrite = true)
        val stampLines = writeStamps(matching, folder, anchors)
        val signature = signFile(copy, signing, folder)
        val name = file.name

        val sb = StringBuilder()
        sb.append(heading("Nachweis für „$name“", '='))
        sb.append("aus dem Buch „${book.title}“")
        if (book.authors.isNotEmpty()) sb.append(" von ${book.authors.joinToString(", ")}")
        sb.append(" · erstellt mit Zadur am ${longDate(Instant.now())}\n\n")
        sb.append(heading("Was dieser Nachweis belegt", '-'))
        sb.append("Die Datei „$name“ hat die SHA-256-Prüfsumme\n  ${digest.toHex()}\n– einen digitalen Fingerabdruck: Ändert sich auch nur ein Zeichen, ändert sich die Prüfsumme.\n\n")
        sb.append(stampParagraph(stampLines, "genau diese Datei"))
        if (signature != null && signing != null) {
            sb.append("Außerdem ist die Datei signiert (${signing.label}). Die Signatur zeigt, dass sie von der\nPerson stammt, die diesen Schlüssel besitzt.\n\n")
        }
        sb.append(heading("So prüfen Sie den Nachweis", '-'))
        sb.append(HOW_TO)
        sb.append("1. Die Prüfsumme der Datei:\n     shasum -a 256 \"$name\"\n   Es muss ${digest.toHex()} erscheinen.\n\n")
        sb.append(checkSteps(stampLines, name, 2))
        if (signature != null) {
            sb.append("${if (stampLines.isEmpty()) 2 else 3}. ${signature.instructions}\n\n")
        }
        sb.append(heading("Technische Angaben", '-'))
        sb.append("SHA-256 der Datei: ${digest.toHex()}\n")
        matching.firstOrNull()?.commit?.let { sb.append("Exportiert aus Version (git-Commit): $it\n") }
        sb.append(technicalStamps(stampLines))
        File(folder, "LIESMICH.txt").writeText(sb.toString(), Charsets.UTF_8)
        return folder
    }

    private fun safeFileName(authority: String): String {
        val bad = setOf('/', ':', '"', '\\', '$', '`', '!')
        return buildString {
            for (ch in authority) {
                append(if (ch in bad || Character.isISOControl(ch) || ch == '\n' || ch == '\r') '-' else ch)
            }
        }
    }

    private fun listName(name: String): String =
        name.split(Regex("""[,\s]+""")).filter { it.isNotEmpty() }.joinToString("-")

    private fun writeStamps(stamps: List<StampRecord>, folder: File, anchors: List<X509Certificate>?): List<StampFile> {
        val used = HashSet<String>()
        val cf = CertificateFactory.getInstance("X.509")
        return stamps.map { rec ->
            val plain = safeFileName(rec.authority)
            var name = plain
            var n = 2
            while (listName(name) in used) {
                name = "$plain $n"
                n++
            }
            used.add(listName(name))
            val tsrFile = "Zeitstempel – $name.tsr"
            val pemFile = "Zertifikate-${listName(name)}.pem"
            File(folder, tsrFile).writeBytes(rec.response)
            val verification = rec.verify(anchors)
            var rootName: String? = null
            var rootFp: String? = null
            if (verification != null) {
                val certs = verification.embedded.ifEmpty { verification.chain }
                File(folder, pemFile).writeText(Rfc3161.pem(certs), Charsets.UTF_8)
                verification.chain.lastOrNull()?.let { rootDer ->
                    try {
                        val cert = cf.generateCertificate(ByteArrayInputStream(rootDer)) as X509Certificate
                        rootName = ServerCertificate.fromX509(cert).subject
                        rootFp = rootDer.sha256().joinToString(":") { "%02X".format(it) }
                    } catch (_: Exception) {
                    }
                }
            }
            StampFile(rec, tsrFile, pemFile, verification, rootName, rootFp)
        }
    }

    private suspend fun signFile(file: File, signer: Signer?, folder: File): DetachedSignature? {
        if (signer == null) return null
        return try {
            val sig = signer.sign(file)
            for ((name, bytes) in sig.files) File(folder, name).writeBytes(bytes)
            sig
        } catch (_: Exception) {
            null
        }
    }

    private fun stampParagraph(stamps: List<StampFile>, what: String): String {
        if (stamps.isEmpty()) return "Für $what gibt es noch keinen Zeitstempel.\n\n"
        val sb = StringBuilder()
        sb.append(
            if (stamps.size == 1) {
                "Ein unabhängiger Zeitstempeldienst hat mit seiner digitalen Unterschrift bestätigt, dass es\n$what zu folgendem Zeitpunkt gab:\n\n"
            } else {
                "Unabhängige Zeitstempeldienste haben mit ihrer digitalen Unterschrift bestätigt, dass es\n$what zu folgenden Zeitpunkten gab:\n\n"
            }
        )
        for (s in stamps) {
            sb.append("  • ${s.record.authority}: ${longDate(s.verification?.time ?: s.record.time)}\n")
        }
        sb.append("\nDie Dienste haben dabei nur die Prüfsumme gesehen, nie den Text.\n\n")
        return sb.toString()
    }

    private val HOW_TO = """
        Dafür genügt das Terminal auf einem Mac oder unter Linux. Alle Befehle werden in diesem
        Ordner ausgeführt (im Terminal „cd “ tippen, den Ordner ins Fenster ziehen, Return).


    """.trimIndent()

    private fun checkSteps(stamps: List<StampFile>, data: String, first: Int): String {
        if (stamps.isEmpty()) return ""
        val sb = StringBuilder()
        sb.append("$first. Die Zeitstempel gelten für „$data“ und sind echt:\n")
        for (s in stamps) {
            sb.append("     openssl ts -verify -data \"$data\" -in \"${s.file}\" -CAfile /etc/ssl/cert.pem -untrusted \"${s.certificates}\"\n")
        }
        sb.append(
            """
               Es muss jeweils „Verification: OK“ erscheinen. Den bestätigten Zeitpunkt zeigt:
                 openssl ts -reply -in "${stamps[0].file}" -text
               /etc/ssl/cert.pem enthält die Wurzelzertifikate des Systems (unter Linux je nach
               System z. B. /etc/ssl/certs/ca-certificates.crt). Welches Wurzelzertifikat jeder Dienst
               verwendet, steht unten unter „Technische Angaben“.


            """.trimIndent()
        )
        return sb.toString()
    }

    private fun technicalStamps(stamps: List<StampFile>): String = buildString {
        for (s in stamps) {
            append("Zeitstempel ${s.record.authority} (RFC 3161): ${s.file}")
            s.verification?.let { append(", Seriennummer ${it.serial}, ausgestellt von „${it.signer}“") }
            if (s.rootName != null && s.rootFingerprint != null) {
                append("\n  Wurzelzertifikat: „${s.rootName}“, SHA-256-Fingerabdruck\n  ${s.rootFingerprint}")
            }
            append('\n')
        }
    }

    fun describe(info: SignatureInfo): String = when (info.state) {
        SignatureInfo.State.GOOD -> "gültig"
        SignatureInfo.State.UNKNOWN_KEY -> "gültig, Schlüssel nicht hinterlegt"
        SignatureInfo.State.EXPIRED -> "gültig, Schlüssel inzwischen abgelaufen"
        SignatureInfo.State.BAD -> "UNGÜLTIG"
        SignatureInfo.State.CANNOT_CHECK -> "auf diesem Gerät nicht prüfbar"
        SignatureInfo.State.UNSIGNED -> "nicht signiert"
    }

    private fun heading(title: String, underline: Char): String =
        "$title\n${underline.toString().repeat(title.length)}\n\n"

    fun longDate(date: Instant): String =
        DateTimeFormatter.ofPattern("EEEE, d. MMMM yyyy, HH:mm:ss 'Uhr' (zzz)", Locale.GERMAN)
            .withZone(ZoneId.systemDefault())
            .format(date)
}
