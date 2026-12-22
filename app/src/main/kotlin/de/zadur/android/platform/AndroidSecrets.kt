package de.zadur.android.platform

import android.content.Context
import android.content.SharedPreferences
import android.os.Build
import androidx.security.crypto.EncryptedSharedPreferences
import androidx.security.crypto.MasterKey
import de.zadur.core.crypto.KnownCertificate
import de.zadur.core.crypto.ServerCertificateStore
import de.zadur.core.crypto.ServerTrustStore
import de.zadur.core.crypto.SshSigner
import de.zadur.core.git.HttpLogin
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import java.time.Instant
import java.util.Base64

/** Encrypted storage backed by Android Keystore for server tokens and device Ed25519 signing keys. */
class AndroidSecrets(context: Context) {
    private val prefs: SharedPreferences = createEncryptedPrefs(context)

    private fun createEncryptedPrefs(context: Context): SharedPreferences = try {
        val masterKey = MasterKey.Builder(context)
            .setKeyScheme(MasterKey.KeyScheme.AES256_GCM)
            .build()
        EncryptedSharedPreferences.create(
            context,
            "zadur_secrets_encrypted",
            masterKey,
            EncryptedSharedPreferences.PrefKeyEncryptionScheme.AES256_SIV,
            EncryptedSharedPreferences.PrefValueEncryptionScheme.AES256_GCM
        )
    } catch (_: Exception) {
        context.getSharedPreferences("zadur_secrets_fallback", Context.MODE_PRIVATE)
    }

    fun getLogin(server: String): HttpLogin? {
        val user = prefs.getString("login_user_$server", null) ?: return null
        val pass = prefs.getString("login_pass_$server", null) ?: return null
        return HttpLogin(user, pass)
    }

    fun saveLogin(server: String, login: HttpLogin) {
        prefs.edit()
            .putString("login_user_$server", login.username)
            .putString("login_pass_$server", login.password)
            .apply()
    }

    fun deleteLogin(server: String) {
        prefs.edit()
            .remove("login_user_$server")
            .remove("login_pass_$server")
            .apply()
    }

    /** Returns or lazily generates this Android device's Ed25519 signing key. */
    fun getOrCreateSigner(): SshSigner {
        val existingB64 = prefs.getString(KEY_ED25519_SEED, null)
        val seed = if (existingB64 != null) {
            Base64.getDecoder().decode(existingB64)
        } else {
            val fresh = SshSigner.generateSeed()
            prefs.edit().putString(KEY_ED25519_SEED, Base64.getEncoder().encodeToString(fresh)).apply()
            fresh
        }
        val model = Build.MODEL?.trim()?.takeIf { it.isNotEmpty() } ?: "Android"
        return SshSigner(seed, "AndZadur – Signatur – $model")
    }

    fun hasSigner(): Boolean = prefs.getString(KEY_ED25519_SEED, null) != null

    companion object {
        private const val KEY_ED25519_SEED = "device_ed25519_seed_v1"
    }
}

class AndroidServerTrustStore(context: Context) : ServerTrustStore {
    private val prefs = context.getSharedPreferences("zadur_trust", Context.MODE_PRIVATE)
    private val key = "trusted_servers"

    val hasRecords: Boolean get() = prefs.contains(key)

    fun beginWith(addresses: Collection<String>) {
        if (hasRecords) return
        prefs.edit().putStringSet(key, addresses.toSet()).apply()
    }

    @Synchronized
    override fun isTrusted(address: String): Boolean =
        address in (prefs.getStringSet(key, emptySet()) ?: emptySet())

    @Synchronized
    override fun trust(address: String) {
        val set = (prefs.getStringSet(key, emptySet()) ?: emptySet()).toMutableSet()
        set.add(address)
        prefs.edit().putStringSet(key, set).apply()
    }
}

@Serializable
private data class StoredCert(val derB64: String?, val sinceEpochSec: Long)

class AndroidServerCertificateStore(context: Context) : ServerCertificateStore {
    private val prefs = context.getSharedPreferences("zadur_certs", Context.MODE_PRIVATE)
    private val key = "known_certs_json"
    private val json = Json { ignoreUnknownKeys = true }

    @get:Synchronized
    override val known: Map<String, KnownCertificate>
        get() {
            val raw = prefs.getString(key, null) ?: return emptyMap()
            return try {
                val map = json.decodeFromString<Map<String, StoredCert>>(raw)
                map.mapValues { (_, v) ->
                    KnownCertificate(
                        der = v.derB64?.let { Base64.getDecoder().decode(it) },
                        since = Instant.ofEpochSecond(v.sinceEpochSec)
                    )
                }
            } catch (_: Exception) {
                emptyMap()
            }
        }

    @Synchronized
    override fun remember(certificate: KnownCertificate?, server: String) {
        val current = known.toMutableMap()
        if (certificate == null) current.remove(server) else current[server] = certificate
        val encoded = current.mapValues { (_, v) ->
            StoredCert(
                derB64 = v.der?.let { Base64.getEncoder().encodeToString(it) },
                sinceEpochSec = v.since.epochSecond
            )
        }
        prefs.edit().putString(key, json.encodeToString(encoded)).apply()
    }
}
