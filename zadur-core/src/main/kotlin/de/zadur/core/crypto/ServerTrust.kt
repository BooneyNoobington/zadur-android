package de.zadur.core.crypto

import java.io.ByteArrayInputStream
import java.net.InetAddress
import java.security.MessageDigest
import java.security.cert.CertificateFactory
import java.security.cert.X509Certificate
import java.time.Instant
import java.util.Base64
import javax.security.auth.x500.X500Principal

/** Trusted server addresses (prevents silent push to an unknown server from an untrusted book). */
interface ServerTrustStore {
    fun isTrusted(address: String): Boolean
    fun trust(address: String)
}

class MemoryServerTrust : ServerTrustStore {
    private val addresses = HashSet<String>()
    @Synchronized override fun isTrusted(address: String): Boolean = address in addresses
    @Synchronized override fun trust(address: String) { addresses.add(address) }
}

object ServerTrust {
    @Volatile var store: ServerTrustStore = MemoryServerTrust()
}

/** Parsed X.509 server certificate for TOFU display & verification. */
data class ServerCertificate(
    val der: ByteArray,
    val subject: String,
    val issuer: String,
    val isSelfIssued: Boolean,
    val names: List<String>,
    val validFrom: Instant,
    val validUntil: Instant,
    private val publicKeyEncoded: ByteArray,
    private val ipAddresses: List<String>
) {
    enum class Flaw { NOT_YET_VALID, EXPIRED, OTHER_NAME }

    val fingerprint: String
        get() = MessageDigest.getInstance("SHA-256").digest(der)
            .joinToString(":") { "%02X".format(it) }

    val keyPin: String
        get() = "sha256//" + Base64.getEncoder().encodeToString(
            MessageDigest.getInstance("SHA-256").digest(publicKeyEncoded)
        )

    fun hasSameKey(other: ServerCertificate): Boolean = publicKeyEncoded.contentEquals(other.publicKeyEncoded)

    fun flaws(host: String, at: Instant = Instant.now()): List<Flaw> = buildList {
        if (at.isBefore(validFrom)) add(Flaw.NOT_YET_VALID)
        if (at.isAfter(validUntil)) add(Flaw.EXPIRED)
        if (!isFor(host)) add(Flaw.OTHER_NAME)
    }

    fun isFor(host: String): Boolean {
        val cleanHost = host.trim('[', ']').lowercase()
        val hostAddr = tryParseIp(cleanHost)
        if (hostAddr != null) {
            return ipAddresses.any { tryParseIp(it)?.contentEquals(hostAddr) == true }
        }
        return names.any { rawName ->
            val n = rawName.lowercase()
            if (n == cleanHost) return@any true
            if (n.startsWith("*.")) {
                val dot = cleanHost.indexOf('.')
                if (dot > 0 && cleanHost.substring(dot) == n.drop(1)) return@any true
            }
            false
        }
    }

    override fun equals(other: Any?): Boolean = other is ServerCertificate && der.contentEquals(other.der)
    override fun hashCode(): Int = der.contentHashCode()

    companion object {
        fun fromDer(der: ByteArray): ServerCertificate? = try {
            val cf = CertificateFactory.getInstance("X.509")
            val cert = cf.generateCertificate(ByteArrayInputStream(der)) as X509Certificate
            fromX509(cert)
        } catch (_: Exception) {
            null
        }

        fun fromX509(cert: X509Certificate): ServerCertificate {
            val subject = extractDisplayName(cert.subjectX500Principal)
            val issuer = extractDisplayName(cert.issuerX500Principal)
            val names = mutableListOf<String>()
            val ips = mutableListOf<String>()
            try {
                cert.subjectAlternativeNames?.forEach { entry ->
                    val type = (entry.getOrNull(0) as? Int) ?: return@forEach
                    val value = entry.getOrNull(1)?.toString() ?: return@forEach
                    when (type) {
                        2 -> names.add(plain(value))
                        7 -> {
                            val clean = plain(value)
                            names.add(clean)
                            ips.add(clean)
                        }
                    }
                }
            } catch (_: Exception) {
            }
            return ServerCertificate(
                der = cert.encoded,
                subject = subject,
                issuer = issuer,
                isSelfIssued = cert.subjectX500Principal == cert.issuerX500Principal,
                names = names,
                validFrom = cert.notBefore.toInstant(),
                validUntil = cert.notAfter.toInstant(),
                publicKeyEncoded = cert.publicKey.encoded,
                ipAddresses = ips
            )
        }

        private fun extractDisplayName(principal: X500Principal): String {
            val dn = principal.getName(X500Principal.RFC2253)
            val map = linkedMapOf<String, String>()
            for (part in dn.split(',')) {
                val eq = part.indexOf('=')
                if (eq > 0) {
                    val k = part.substring(0, eq).trim().uppercase()
                    val v = part.substring(eq + 1).trim()
                    map.putIfAbsent(k, plain(v))
                }
            }
            return map["CN"] ?: map["O"] ?: map.values.firstOrNull().orEmpty()
        }

        private fun plain(s: String): String {
            val cleaned = s.filter { !Character.isISOControl(it) && it != '\n' && it != '\r' }.trim()
            return if (cleaned.length > 100) cleaned.take(100) + "…" else cleaned
        }

        private fun tryParseIp(host: String): ByteArray? {
            if (!host.any { it == '.' || it == ':' } || host.any { it.isLetter() && it !in 'a'..'f' && it !in 'A'..'F' }) {
                return null
            }
            return try {
                InetAddress.getByName(host).address
            } catch (_: Exception) {
                null
            }
        }
    }
}

class UntrustedCertificateException(
    val server: String,
    val host: String,
    val certificate: ServerCertificate,
    val previous: ServerCertificate?,
    val isChange: Boolean
) : Exception(
    if (!isChange) "Das Zertifikat von $server ist hier noch nicht bestätigt."
    else "$server weist sich mit einem anderen Zertifikat aus als bisher."
)

data class KnownCertificate(
    val der: ByteArray?,
    val since: Instant = Instant.now()
) {
    val certificate: ServerCertificate? get() = der?.let(ServerCertificate::fromDer)
    override fun equals(other: Any?): Boolean =
        other is KnownCertificate && (der?.contentEquals(other.der ?: byteArrayOf()) ?: (other.der == null)) && since == other.since
    override fun hashCode(): Int = (der?.contentHashCode() ?: 0) * 31 + since.hashCode()
}

interface ServerCertificateStore {
    val known: Map<String, KnownCertificate>
    fun remember(certificate: KnownCertificate?, server: String)
}

class MemoryServerCertificates : ServerCertificateStore {
    private val map = LinkedHashMap<String, KnownCertificate>()
    @get:Synchronized override val known: Map<String, KnownCertificate> get() = map.toMap()
    @Synchronized override fun remember(certificate: KnownCertificate?, server: String) {
        if (certificate == null) map.remove(server) else map[server] = certificate
    }
}

object ServerCertificates {
    @Volatile var store: ServerCertificateStore = MemoryServerCertificates()

    sealed interface Answer {
        data object Fine : Answer
        data object Unknown : Answer
        data class Changed(val from: ServerCertificate?) : Answer
    }

    data class AgreedEntry(val server: String, val certificate: ServerCertificate, val since: Instant)

    fun trustedByDevice(server: String) {
        if (store.known[server] == null) store.remember(KnownCertificate(der = null), server)
    }

    fun check(certificate: ServerCertificate, server: String): Answer {
        val known = store.known[server] ?: return Answer.Unknown
        val agreed = known.certificate ?: return Answer.Changed(null)
        if (agreed.der.contentEquals(certificate.der)) return Answer.Fine
        if (!agreed.hasSameKey(certificate)) return Answer.Changed(agreed)
        store.remember(KnownCertificate(certificate.der, known.since), server)
        return Answer.Fine
    }

    fun agree(certificate: ServerCertificate, server: String) {
        store.remember(KnownCertificate(certificate.der), server)
    }

    fun forget(server: String) {
        store.remember(null, server)
    }

    val agreed: List<AgreedEntry>
        get() = store.known.entries.mapNotNull { (server, k) ->
            k.certificate?.let { AgreedEntry(server, it, k.since) }
        }.sortedBy { it.server }
}
