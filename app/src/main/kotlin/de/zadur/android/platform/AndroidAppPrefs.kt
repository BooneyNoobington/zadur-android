package de.zadur.android.platform

import android.content.Context
import de.zadur.core.crypto.TimestampAuthority
import de.zadur.core.model.ZadurId
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json

enum class ThemeMode(val raw: String, val label: String) {
    SYSTEM("system", "Wie System"),
    LIGHT("light", "Hell"),
    DARK("dark", "Dunkel");

    companion object {
        fun fromRaw(raw: String?): ThemeMode = entries.firstOrNull { it.raw == raw } ?: SYSTEM
    }
}

/** Persistent user preferences for Zadur on Android. */
class AndroidAppPrefs(context: Context) {
    private val prefs = context.getSharedPreferences("zadur_prefs", Context.MODE_PRIVATE)
    private val json = Json { ignoreUnknownKeys = true }

    var authorName: String
        get() = prefs.getString("author_name", "").orEmpty()
        set(v) = prefs.edit().putString("author_name", v).apply()

    var authorEmail: String
        get() = prefs.getString("author_email", "").orEmpty()
        set(v) = prefs.edit().putString("author_email", v).apply()

    var checkSpelling: Boolean
        get() = prefs.getBoolean("check_spelling", true)
        set(v) = prefs.edit().putBoolean("check_spelling", v).apply()

    var syncsByItself: Boolean
        get() = prefs.getBoolean("syncs_by_itself", true)
        set(v) = prefs.edit().putBoolean("syncs_by_itself", v).apply()

    var signingEnabled: Boolean
        get() = prefs.getBoolean("signing_enabled", false)
        set(v) = prefs.edit().putBoolean("signing_enabled", v).apply()

    var timestampsEnabled: Boolean
        get() = prefs.getBoolean("timestamps_enabled", false)
        set(v) = prefs.edit().putBoolean("timestamps_enabled", v).apply()

    var timestampAuthorities: List<TimestampAuthority>
        get() {
            val raw = prefs.getString("timestamp_authorities", null) ?: return TimestampAuthority.DEFAULTS
            return try {
                json.decodeFromString<List<TimestampAuthority>>(raw)
            } catch (_: Exception) {
                TimestampAuthority.DEFAULTS
            }
        }
        set(v) = prefs.edit().putString("timestamp_authorities", json.encodeToString(v)).apply()

    var textScale: Float
        get() = prefs.getFloat("text_scale", 1.0f).coerceIn(0.8f, 2.0f)
        set(v) = prefs.edit().putFloat("text_scale", v.coerceIn(0.8f, 2.0f)).apply()

    var dailyWordGoal: Int
        get() = prefs.getInt("daily_word_goal", 500)
        set(v) = prefs.edit().putInt("daily_word_goal", v.coerceAtLeast(0)).apply()

    var backupKeepCount: Int
        get() = prefs.getInt("backup_keep_count", 10).coerceIn(1, 50)
        set(v) = prefs.edit().putInt("backup_keep_count", v.coerceIn(1, 50)).apply()

    var autoBackupEnabled: Boolean
        get() = prefs.getBoolean("auto_backup_enabled", true)
        set(v) = prefs.edit().putBoolean("auto_backup_enabled", v).apply()

    var lastAutoBackupMillis: Long
        get() = prefs.getLong("last_auto_backup_ms", 0L)
        set(v) = prefs.edit().putLong("last_auto_backup_ms", v).apply()

    var backupTreeUri: String?
        get() = prefs.getString("backup_tree_uri", null)
        set(v) = prefs.edit().putString("backup_tree_uri", v).apply()

    var themeMode: ThemeMode
        get() = ThemeMode.fromRaw(prefs.getString("theme_mode", null))
        set(v) = prefs.edit().putString("theme_mode", v.raw).apply()

    var seededSampleBook: Boolean
        get() = prefs.getBoolean("seeded_sample_book", false)
        set(v) = prefs.edit().putBoolean("seeded_sample_book", v).apply()

    val deviceId: String
        get() {
            val existing = prefs.getString("device_id", null)
            if (existing != null) return existing
            val created = "and-${ZadurId.make()}"
            prefs.edit().putString("device_id", created).apply()
            return created
        }
}
