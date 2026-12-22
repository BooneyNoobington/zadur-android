package de.zadur.core.crypto

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import org.bouncycastle.asn1.ASN1ObjectIdentifier
import org.bouncycastle.asn1.nist.NISTObjectIdentifiers
import org.bouncycastle.cert.X509CertificateHolder
import org.bouncycastle.cms.jcajce.JcaSimpleSignerInfoVerifierBuilder
import org.bouncycastle.tsp.TSPAlgorithms
import org.bouncycastle.tsp.TimeStampRequestGenerator
import org.bouncycastle.tsp.TimeStampResponse
import java.io.ByteArrayInputStream
import java.math.BigInteger
import java.net.HttpURLConnection
import java.net.URL
import java.security.KeyStore
import java.security.SecureRandom
import java.security.cert.CertificateFactory
import java.security.cert.PKIXParameters
import java.security.cert.TrustAnchor
import java.security.cert.X509Certificate
import java.time.Instant
import java.util.Base64
import java.util.Date
import javax.net.ssl.TrustManagerFactory
import javax.net.ssl.X509TrustManager

@Serializable
data class TimestampAuthority(
    val name: String,
    val url: String
) {
    val id: String get() = url

    companion object {
        val DEFAULTS = listOf(
            TimestampAuthority("DigiCert", "http://timestamp.digicert.com"),
            TimestampAuthority("Sectigo", "http://timestamp.sectigo.com")
        )
    }
}

sealed class TimestampException(message: String) : Exception(message) {
    class Unreachable(name: String, detail: String) : TimestampException("$name ist nicht erreichbar: $detail")
    class Refused(name: String, detail: String) : TimestampException("$name hat keinen Zeitstempel ausgestellt: $detail")
    class Invalid(name: String, detail: String) : TimestampException("Die Antwort von $name ist kein gültiger Zeitstempel: $detail")
    class Mismatch(name: String) : TimestampException("Der Zeitstempel von $name gilt nicht für diese Prüfsumme.")
}

data class TrustedTimestamp(
    val authority: String,
    val response: ByteArray,
    val time: Instant,
    val digest: ByteArray
)

data class TimestampVerification(
    val time: Instant,
    val digest: ByteArray,
    val serial: String,
    val policy: String,
    val nonce: BigInteger?,
    val signer: String,
    val trusted: Boolean,
    val trustProblem: String?,
    val chain: List<ByteArray>,
    val embedded: List<ByteArray>
)

object Rfc3161 {
    private val sha256Oid: ASN1ObjectIdentifier = NISTObjectIdentifiers.id_sha256

    fun request(digest: ByteArray, nonce: BigInteger): ByteArray {
        val gen = TimeStampRequestGenerator().apply { setCertReq(true) }
        return gen.generate(TSPAlgorithms.SHA256, digest, nonce).encoded
    }

    fun verify(responseBytes: ByteArray, anchors: List<X509Certificate>? = null): TimestampVerification {
        val tsr = try {
            TimeStampResponse(responseBytes)
        } catch (e: Exception) {
            throw TimestampException.Invalid("Der Dienst", "unlesbare Antwort: ${e.message}")
        }
        if (tsr.status > 1 || tsr.timeStampToken == null) {
            throw TimestampException.Refused("Der Dienst", tsr.statusString ?: "Status ${tsr.status}")
        }
        val token = tsr.timeStampToken
        val info = token.timeStampInfo
        if (info.messageImprintAlgOID != sha256Oid) {
            throw TimestampException.Invalid("Der Dienst", "kein SHA-256")
        }

        val cf = CertificateFactory.getInstance("X.509")
        @Suppress("UNCHECKED_CAST")
        val allCertHolders = token.certificates.getMatches(null) as Collection<X509CertificateHolder>
        val embeddedCerts = allCertHolders.map {
            cf.generateCertificate(ByteArrayInputStream(it.encoded)) as X509Certificate
        }

        @Suppress("UNCHECKED_CAST")
        val signerHolder = (token.certificates.getMatches(token.sid as org.bouncycastle.util.Selector<X509CertificateHolder>) as Collection<X509CertificateHolder>)
            .firstOrNull() ?: throw TimestampException.Invalid("Der Dienst", "Signatur-Zertifikat fehlt")
        val signerCert = cf.generateCertificate(ByteArrayInputStream(signerHolder.encoded)) as X509Certificate

        try {
            val verifier = JcaSimpleSignerInfoVerifierBuilder().setProvider(bcProvider).build(signerCert)
            token.validate(verifier)
        } catch (_: Exception) {
            throw TimestampException.Invalid("Der Dienst", "die Unterschrift passt nicht")
        }

        val trustResult = checkTrust(signerCert, embeddedCerts, info.genTime, anchors)
        return TimestampVerification(
            time = info.genTime.toInstant(),
            digest = info.messageImprintDigest,
            serial = info.serialNumber.toByteArray().toHex(),
            policy = info.policy.id,
            nonce = info.nonce,
            signer = ServerCertificate.fromX509(signerCert).subject.ifEmpty { "?" },
            trusted = trustResult.trusted,
            trustProblem = trustResult.problem,
            chain = trustResult.chain.map { it.encoded },
            embedded = embeddedCerts.map { it.encoded }
        )
    }

    private data class TrustResult(val trusted: Boolean, val problem: String?, val chain: List<X509Certificate>)

    private fun checkTrust(
        leaf: X509Certificate,
        embedded: List<X509Certificate>,
        atDate: Date,
        customAnchors: List<X509Certificate>?
    ): TrustResult {
        return try {
            val roots: Set<TrustAnchor> = if (customAnchors != null) {
                customAnchors.map { TrustAnchor(it, null) }.toSet()
            } else {
                val tmf = TrustManagerFactory.getInstance(TrustManagerFactory.getDefaultAlgorithm())
                tmf.init(null as KeyStore?)
                val x509Tm = tmf.trustManagers.filterIsInstance<X509TrustManager>().firstOrNull()
                x509Tm?.acceptedIssuers?.map { TrustAnchor(it, null) }?.toSet() ?: emptySet()
            }
            if (roots.isEmpty()) return TrustResult(false, "Keine Wurzelzertifikate verfügbar", listOf(leaf))

            val selector = java.security.cert.X509CertSelector().apply { certificate = leaf }
            val store = java.security.cert.CertStore.getInstance(
                "Collection",
                java.security.cert.CollectionCertStoreParameters(embedded + leaf)
            )
            val params = java.security.cert.PKIXBuilderParameters(roots, selector).apply {
                addCertStore(store)
                isRevocationEnabled = false
                date = atDate
            }
            val builder = java.security.cert.CertPathBuilder.getInstance("PKIX")
            val result = builder.build(params) as java.security.cert.PKIXCertPathBuilderResult
            val certs = result.certPath.certificates.filterIsInstance<X509Certificate>() +
                listOfNotNull(result.trustAnchor.trustedCert)
            TrustResult(true, null, certs)
        } catch (e: Exception) {
            TrustResult(false, e.message, listOf(leaf) + embedded.filterNot { it == leaf })
        }
    }

    fun pem(certificates: List<ByteArray>): String =
        certificates.joinToString("") { der ->
            val lines = Base64.getEncoder().encodeToString(der).chunked(64).joinToString("\n")
            "-----BEGIN CERTIFICATE-----\n$lines\n-----END CERTIFICATE-----\n"
        }
}

class TimestampClient(
    private val transport: suspend (URL, ByteArray) -> ByteArray = ::defaultHttp,
    private val anchors: List<X509Certificate>? = null
) {
    suspend fun stamp(digest: ByteArray, authority: TimestampAuthority): TrustedTimestamp {
        val url = try {
            URL(authority.url).also {
                if (it.protocol != "http" && it.protocol != "https") throw IllegalArgumentException()
            }
        } catch (_: Exception) {
            throw TimestampException.Unreachable(authority.name, "Die Adresse „${authority.url}“ ist ungültig.")
        }

        val nonceBytes = ByteArray(8).also { SecureRandom().nextBytes(it) }
        nonceBytes[0] = ((nonceBytes[0].toInt() and 0x7F) or 0x01).toByte()
        val nonce = BigInteger(1, nonceBytes)
        val reqBytes = Rfc3161.request(digest, nonce)

        val response = try {
            transport(url, reqBytes)
        } catch (e: Exception) {
            throw TimestampException.Unreachable(authority.name, e.message ?: "Verbindungsfehler")
        }

        val verification = try {
            Rfc3161.verify(response, anchors)
        } catch (e: TimestampException.Refused) {
            throw TimestampException.Refused(authority.name, e.message ?: "abgelehnt")
        } catch (e: TimestampException.Invalid) {
            throw TimestampException.Invalid(authority.name, e.message ?: "ungültig")
        }

        if (!verification.digest.contentEquals(digest) || (verification.nonce != null && verification.nonce != nonce)) {
            throw TimestampException.Mismatch(authority.name)
        }
        return TrustedTimestamp(authority.name, response, verification.time, digest)
    }

    companion object {
        suspend fun defaultHttp(url: URL, body: ByteArray): ByteArray = withContext(Dispatchers.IO) {
            val conn = (url.openConnection() as HttpURLConnection).apply {
                requestMethod = "POST"
                connectTimeout = 20_000
                readTimeout = 20_000
                doOutput = true
                setRequestProperty("Content-Type", "application/timestamp-query")
                setRequestProperty("Accept", "application/timestamp-reply")
            }
            try {
                conn.outputStream.use { it.write(body) }
                val code = conn.responseCode
                if (code != 200) throw IllegalStateException("HTTP $code")
                conn.inputStream.use { it.readBytes() }
            } finally {
                conn.disconnect()
            }
        }
    }
}
