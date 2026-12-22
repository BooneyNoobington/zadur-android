package de.zadur.core.crypto

import de.zadur.core.git.VersionMessage
import org.bouncycastle.cms.CMSSignedData
import org.bouncycastle.cms.jcajce.JcaSimpleSignerInfoVerifierBuilder
import org.bouncycastle.crypto.params.Ed25519PrivateKeyParameters
import org.bouncycastle.crypto.params.Ed25519PublicKeyParameters
import org.bouncycastle.crypto.signers.Ed25519Signer
import org.bouncycastle.jce.provider.BouncyCastleProvider
import java.io.ByteArrayOutputStream
import java.io.File
import java.math.BigInteger
import java.security.AlgorithmParameters
import java.security.KeyFactory
import java.security.MessageDigest
import java.security.SecureRandom
import java.security.Signature
import java.security.cert.CertificateFactory
import java.security.cert.X509Certificate
import java.security.spec.ECGenParameterSpec
import java.security.spec.ECParameterSpec
import java.security.spec.ECPoint
import java.security.spec.ECPublicKeySpec
import java.security.spec.RSAPublicKeySpec
import java.time.Instant
import java.util.Base64

internal val bcProvider: BouncyCastleProvider by lazy { BouncyCastleProvider() }

internal fun ByteArray.sha256(): ByteArray = MessageDigest.getInstance("SHA-256").digest(this)
internal fun ByteArray.sha512(): ByteArray = MessageDigest.getInstance("SHA-512").digest(this)
internal fun ByteArray.sha1Hex(): String = MessageDigest.getInstance("SHA-1").digest(this).toHex()
internal fun ByteArray.toHex(): String = joinToString("") { "%02x".format(it) }
internal fun String.hexToBytes(): ByteArray? {
    if (length % 2 != 0) return null
    return try {
        ByteArray(length / 2) { i -> substring(i * 2, i * 2 + 2).toInt(16).toByte() }
    } catch (_: Exception) {
        null
    }
}

internal object SshWire {
    class Reader(private val data: ByteArray) {
        private var pos = 0

        fun uint32(): Int? {
            if (pos + 4 > data.size) return null
            val v = ((data[pos].toInt() and 0xFF) shl 24) or
                ((data[pos + 1].toInt() and 0xFF) shl 16) or
                ((data[pos + 2].toInt() and 0xFF) shl 8) or
                (data[pos + 3].toInt() and 0xFF)
            pos += 4
            return v
        }

        fun bytes(): ByteArray? {
            val len = uint32() ?: return null
            if (len < 0 || pos + len > data.size) return null
            val out = data.copyOfRange(pos, pos + len)
            pos += len
            return out
        }

        fun text(): String? = bytes()?.toString(Charsets.UTF_8)
    }

    fun uint32(value: Int): ByteArray = byteArrayOf(
        (value ushr 24).toByte(),
        (value ushr 16).toByte(),
        (value ushr 8).toByte(),
        value.toByte()
    )

    fun bytes(data: ByteArray): ByteArray = uint32(data.size) + data
    fun string(text: String): ByteArray = bytes(text.toByteArray(Charsets.UTF_8))
}

/** An OpenSSH public key (`ssh-ed25519 AAAA... comment`). */
data class SshPublicKey(
    val type: String,
    val blob: ByteArray,
    val comment: String = ""
) {
    val key: String get() = "$type ${Base64.getEncoder().encodeToString(blob)}"
    val line: String get() = if (comment.isEmpty()) key else "$key $comment"
    val fingerprint: String
        get() = "SHA256:" + Base64.getEncoder().withoutPadding().encodeToString(blob.sha256())

    fun verify(signatureBlob: ByteArray, data: ByteArray): Boolean? {
        val keyReader = SshWire.Reader(blob)
        val sigReader = SshWire.Reader(signatureBlob)
        keyReader.text() // type
        val algorithm = sigReader.text() ?: return false
        val value = sigReader.bytes() ?: return false

        return when (type) {
            "ssh-ed25519" -> {
                if (algorithm != type) return false
                val raw = keyReader.bytes() ?: return false
                if (raw.size != 32) return false
                try {
                    val pub = Ed25519PublicKeyParameters(raw, 0)
                    val verifier = Ed25519Signer()
                    verifier.init(false, pub)
                    verifier.update(data, 0, data.size)
                    verifier.verifySignature(value)
                } catch (_: Exception) {
                    false
                }
            }
            "ecdsa-sha2-nistp256", "ecdsa-sha2-nistp384", "ecdsa-sha2-nistp521" -> {
                if (algorithm != type) return false
                keyReader.text() ?: return false // curve name
                val pointBytes = keyReader.bytes() ?: return false
                val numReader = SshWire.Reader(value)
                val rBytes = numReader.bytes() ?: return false
                val sBytes = numReader.bytes() ?: return false
                val (curveName, jcaAlg, coordLen) = when {
                    type.endsWith("256") -> Triple("secp256r1", "SHA256withECDSA", 32)
                    type.endsWith("384") -> Triple("secp384r1", "SHA384withECDSA", 48)
                    else -> Triple("secp521r1", "SHA512withECDSA", 66)
                }
                verifyEcdsa(curveName, jcaAlg, coordLen, pointBytes, rBytes, sBytes, data)
            }
            "ssh-rsa" -> {
                val expBytes = keyReader.bytes() ?: return false
                val modBytes = keyReader.bytes() ?: return false
                val jcaAlg = when (algorithm) {
                    "rsa-sha2-512" -> "SHA512withRSA"
                    "rsa-sha2-256" -> "SHA256withRSA"
                    else -> return false
                }
                try {
                    val spec = RSAPublicKeySpec(BigInteger(1, modBytes), BigInteger(1, expBytes))
                    val pub = KeyFactory.getInstance("RSA").generatePublic(spec)
                    Signature.getInstance(jcaAlg).run {
                        initVerify(pub)
                        update(data)
                        verify(value)
                    }
                } catch (_: Exception) {
                    false
                }
            }
            else -> null
        }
    }

    private fun verifyEcdsa(
        curveName: String,
        jcaAlg: String,
        coordLen: Int,
        pointBytes: ByteArray,
        rBytes: ByteArray,
        sBytes: ByteArray,
        data: ByteArray
    ): Boolean {
        return try {
            if (pointBytes.isEmpty() || pointBytes[0] != 0x04.toByte() || pointBytes.size != 1 + 2 * coordLen) return false
            val x = BigInteger(1, pointBytes.copyOfRange(1, 1 + coordLen))
            val y = BigInteger(1, pointBytes.copyOfRange(1 + coordLen, 1 + 2 * coordLen))
            val params = AlgorithmParameters.getInstance("EC", bcProvider).apply {
                init(ECGenParameterSpec(curveName))
            }
            val ecSpec = params.getParameterSpec(ECParameterSpec::class.java)
            val pub = KeyFactory.getInstance("EC", bcProvider).generatePublic(ECPublicKeySpec(ECPoint(x, y), ecSpec))
            val r = BigInteger(1, rBytes)
            val s = BigInteger(1, sBytes)
            val derSig = encodeDerSequence(encodeDerInteger(r), encodeDerInteger(s))
            Signature.getInstance(jcaAlg, bcProvider).run {
                initVerify(pub)
                update(data)
                verify(derSig)
            }
        } catch (_: Exception) {
            false
        }
    }

    private fun encodeDerInteger(v: BigInteger): ByteArray {
        val raw = v.toByteArray()
        return byteArrayOf(0x02) + encodeDerLength(raw.size) + raw
    }

    private fun encodeDerSequence(vararg parts: ByteArray): ByteArray {
        val body = ByteArrayOutputStream()
        for (p in parts) body.write(p)
        val b = body.toByteArray()
        return byteArrayOf(0x30) + encodeDerLength(b.size) + b
    }

    private fun encodeDerLength(len: Int): ByteArray = when {
        len < 0x80 -> byteArrayOf(len.toByte())
        len < 0x100 -> byteArrayOf(0x81.toByte(), len.toByte())
        else -> byteArrayOf(0x82.toByte(), (len ushr 8).toByte(), len.toByte())
    }

    override fun equals(other: Any?): Boolean =
        other is SshPublicKey && type == other.type && blob.contentEquals(other.blob) && comment == other.comment

    override fun hashCode(): Int = (type.hashCode() * 31 + blob.contentHashCode()) * 31 + comment.hashCode()

    companion object {
        fun parseLine(line: String): SshPublicKey? {
            val parts = line.trim().split(Regex("\\s+"), limit = 3)
            if (parts.size < 2) return null
            val blob = try {
                Base64.getDecoder().decode(parts[1])
            } catch (_: Exception) {
                return null
            }
            val key = fromBlob(blob, if (parts.size > 2) parts[2] else "") ?: return null
            return if (key.type == parts[0]) key else null
        }

        fun fromBlob(blob: ByteArray, comment: String = ""): SshPublicKey? {
            val type = SshWire.Reader(blob).text() ?: return null
            return SshPublicKey(type, blob, comment)
        }

        fun fromEd25519Raw(rawPublicKey: ByteArray, comment: String = ""): SshPublicKey {
            val type = "ssh-ed25519"
            val blob = SshWire.string(type) + SshWire.bytes(rawPublicKey)
            return SshPublicKey(type, blob, comment)
        }
    }
}

/** OpenSSH PROTOCOL.sshsig signature used by git commit/tag signing and proof verification. */
data class SshSignature(
    val key: SshPublicKey,
    val namespace: String,
    val hashAlgorithm: String,
    val signature: ByteArray
) {
    fun verify(data: ByteArray, expectedNamespace: String): Boolean? {
        if (namespace != expectedNamespace) return false
        val signed = signedBytes(data, expectedNamespace, hashAlgorithm) ?: return false
        return key.verify(signature, signed)
    }

    override fun equals(other: Any?): Boolean =
        other is SshSignature && key == other.key && namespace == other.namespace &&
            hashAlgorithm == other.hashAlgorithm && signature.contentEquals(other.signature)

    override fun hashCode(): Int =
        ((key.hashCode() * 31 + namespace.hashCode()) * 31 + hashAlgorithm.hashCode()) * 31 + signature.contentHashCode()

    companion object {
        const val GIT_NAMESPACE = "git"
        const val BEGIN = "-----BEGIN SSH SIGNATURE-----"
        const val END = "-----END SSH SIGNATURE-----"
        private val MAGIC = "SSHSIG".toByteArray(Charsets.US_ASCII)

        fun parseArmored(armored: String): SshSignature? {
            val startIdx = armored.indexOf(BEGIN)
            val endIdx = armored.indexOf(END)
            if (startIdx < 0 || endIdx < 0 || startIdx + BEGIN.length > endIdx) return null
            val b64 = armored.substring(startIdx + BEGIN.length, endIdx).filterNot { it.isWhitespace() }
            val bytes = try {
                Base64.getDecoder().decode(b64)
            } catch (_: Exception) {
                return null
            }
            if (bytes.size < MAGIC.size || !bytes.copyOfRange(0, MAGIC.size).contentEquals(MAGIC)) return null
            val reader = SshWire.Reader(bytes.copyOfRange(MAGIC.size, bytes.size))
            if (reader.uint32() != 1) return null
            val keyBlob = reader.bytes() ?: return null
            val key = SshPublicKey.fromBlob(keyBlob) ?: return null
            val ns = reader.text() ?: return null
            reader.bytes() ?: return null // reserved
            val hashAlg = reader.text() ?: return null
            val sigBlob = reader.bytes() ?: return null
            return SshSignature(key, ns, hashAlg, sigBlob)
        }

        internal fun signedBytes(data: ByteArray, namespace: String, hashAlg: String): ByteArray? {
            val digest = when (hashAlg) {
                "sha512" -> data.sha512()
                "sha256" -> data.sha256()
                else -> return null
            }
            return MAGIC + SshWire.string(namespace) + SshWire.string("") +
                SshWire.string(hashAlg) + SshWire.bytes(digest)
        }
    }
}

/** Local Ed25519 signer producing git & ssh-keygen compatible SSHSIG signatures. */
class SshSigner(privateSeed: ByteArray, comment: String) {
    private val privateKey = Ed25519PrivateKeyParameters(privateSeed, 0)
    val publicKey: SshPublicKey = SshPublicKey.fromEd25519Raw(privateKey.generatePublicKey().encoded, comment)

    fun sign(data: ByteArray, namespace: String): String {
        val hashAlg = "sha512"
        val signed = SshSignature.signedBytes(data, namespace, hashAlg)!!
        val signer = Ed25519Signer()
        signer.init(true, privateKey)
        signer.update(signed, 0, signed.size)
        val rawSig = signer.generateSignature()
        val sigBlob = SshWire.string(publicKey.type) + SshWire.bytes(rawSig)
        val packet = "SSHSIG".toByteArray(Charsets.US_ASCII) +
            SshWire.uint32(1) +
            SshWire.bytes(publicKey.blob) +
            SshWire.string(namespace) +
            SshWire.string("") +
            SshWire.string(hashAlg) +
            SshWire.bytes(sigBlob)
        val b64 = Base64.getEncoder().encodeToString(packet).chunked(70).joinToString("\n")
        return "${SshSignature.BEGIN}\n$b64\n${SshSignature.END}\n"
    }

    companion object {
        fun generateSeed(): ByteArray = ByteArray(32).also { SecureRandom().nextBytes(it) }
    }
}

data class SignatureInfo(
    val state: State,
    val key: String,
    val signer: String
) {
    enum class State { GOOD, UNKNOWN_KEY, EXPIRED, BAD, CANNOT_CHECK, UNSIGNED }

    val isSigned: Boolean get() = state != State.UNSIGNED

    fun text(labels: Map<String, String>): String {
        val who = labels[key] ?: if (signer.isEmpty() || signer == "*") key else signer
        return when (state) {
            State.GOOD -> "Signiert – $who"
            State.UNKNOWN_KEY -> "Signiert mit einem Schlüssel, den dieses Buch nicht kennt ($key)"
            State.EXPIRED -> "Signiert – $who; der Schlüssel ist inzwischen abgelaufen"
            State.BAD -> "Die Signatur passt nicht: Diese Version wurde nach dem Signieren verändert."
            State.CANNOT_CHECK -> "Signiert, aber auf diesem Gerät nicht prüfbar"
            State.UNSIGNED -> "Nicht signiert"
        }
    }

    companion object {
        val UNSIGNED = SignatureInfo(State.UNSIGNED, "", "")

        fun verify(
            armored: String,
            payload: ByteArray,
            knownKeys: List<SshPublicKey>,
            date: Instant
        ): SignatureInfo {
            if (SshSignature.BEGIN in armored) {
                val sig = SshSignature.parseArmored(armored) ?: return SignatureInfo(State.BAD, "", "")
                val keyFp = sig.key.fingerprint
                val state = when (sig.verify(payload, SshSignature.GIT_NAMESPACE)) {
                    true -> if (knownKeys.any { it.blob.contentEquals(sig.key.blob) }) State.GOOD else State.UNKNOWN_KEY
                    false -> State.BAD
                    null -> State.CANNOT_CHECK
                }
                return SignatureInfo(state, keyFp, "")
            }
            if ("-----BEGIN SIGNED MESSAGE-----" in armored || "-----BEGIN PKCS7-----" in armored || "-----BEGIN CMS-----" in armored) {
                return verifyCms(armored, payload, date)
            }
            return SignatureInfo(State.CANNOT_CHECK, "", "")
        }

        private fun verifyCms(armored: String, payload: ByteArray, date: Instant): SignatureInfo {
            return try {
                val b64 = armored.lines().filterNot { "-----" in it }.joinToString("").filterNot { it.isWhitespace() }
                val der = Base64.getDecoder().decode(b64)
                val cms = CMSSignedData(org.bouncycastle.cms.CMSProcessableByteArray(payload), der)
                val signerInfo = cms.signerInfos.signers.firstOrNull() ?: return SignatureInfo(State.BAD, "", "")
                @Suppress("UNCHECKED_CAST")
                val matches = cms.certificates.getMatches(signerInfo.sid as org.bouncycastle.util.Selector<org.bouncycastle.cert.X509CertificateHolder>)
                val certHolder = matches.firstOrNull() ?: return SignatureInfo(State.CANNOT_CHECK, "", "")
                val cf = CertificateFactory.getInstance("X.509")
                val x509 = cf.generateCertificate(certHolder.encoded.inputStream()) as X509Certificate
                val verifier = JcaSimpleSignerInfoVerifierBuilder().setProvider(bcProvider).build(x509)
                if (!signerInfo.verify(verifier)) return SignatureInfo(State.BAD, "", "")
                val key = x509.encoded.sha1Hex()
                val name = ServerCertificate.fromX509(x509).subject
                val now = Instant.now()
                val state = when {
                    !now.isBefore(x509.notBefore.toInstant()) && !now.isAfter(x509.notAfter.toInstant()) -> State.GOOD
                    !date.isBefore(x509.notBefore.toInstant()) && !date.isAfter(x509.notAfter.toInstant()) -> State.EXPIRED
                    else -> State.UNKNOWN_KEY
                }
                SignatureInfo(state, key, name)
            } catch (_: Exception) {
                SignatureInfo(State.CANNOT_CHECK, "", "")
            }
        }
    }
}

/** Public keys stored in `signers/` (`*.pub`) so every device verifies every other device's commits. */
class BookSigners(bookDir: File) {
    private val dir = File(bookDir, VersionMessage.SIGNERS_FOLDER)

    data class Signer(val key: SshPublicKey) {
        val fingerprint: String get() = key.fingerprint
        val publicKey: String get() = key.key
        val label: String get() = key.comment
    }

    fun all(): List<Signer> {
        val files = dir.listFiles()?.filter { it.isFile && it.name.endsWith(".pub") }?.sortedBy { it.name } ?: return emptyList()
        return files.mapNotNull { file ->
            val firstLine = try {
                file.readText(Charsets.UTF_8).lineSequence().firstOrNull()
            } catch (_: Exception) {
                null
            }
            firstLine?.let(SshPublicKey::parseLine)?.let(::Signer)
        }
    }

    fun add(key: SshPublicKey, label: String): Boolean {
        if (all().any { it.key.blob.contentEquals(key.blob) }) return false
        dir.mkdirs()
        val safeName = key.fingerprint.removePrefix("SHA256:")
            .replace('/', '_')
            .replace('+', '-')
            .take(24)
        File(dir, "$safeName.pub").writeText("${key.key} $label\n", Charsets.UTF_8)
        return true
    }
}

data class DetachedSignature(
    val files: List<Pair<String, ByteArray>>,
    val instructions: String
) {
    companion object {
        const val NAMESPACE = "stet-nachweis"

        fun ssh(signature: ByteArray, fileName: String, key: SshPublicKey): DetachedSignature {
            val keyFile = "Schlüssel.pub"
            val allowedFile = "Schlüssel.allowed_signers"
            return DetachedSignature(
                files = listOf(
                    "$fileName.sig" to signature,
                    keyFile to "${key.line}\n".toByteArray(Charsets.UTF_8),
                    allowedFile to "autor ${key.line}\n".toByteArray(Charsets.UTF_8)
                ),
                instructions = """
                    Die Signatur (SSH-Schlüssel ${key.fingerprint}):
                         ssh-keygen -Y verify -f "$allowedFile" -I autor -n $NAMESPACE -s "$fileName.sig" < "$fileName"
                       Es muss „Good "$NAMESPACE" signature for autor“ erscheinen.
                """.trimIndent()
            )
        }
    }
}
