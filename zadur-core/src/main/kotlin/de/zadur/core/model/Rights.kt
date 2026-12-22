package de.zadur.core.model

/** Licences and imprint rights wording (Crea §3.3). */
object BookLicense {
    data class Known(
        val id: String,
        val short: String,
        val german: String,
        val english: String,
        val path: String
    ) {
        fun url(language: String): String =
            "https://creativecommons.org/$path" + if (isGerman(language)) "deed.de" else ""

        val isPublicDomain: Boolean get() = id == "CC0-1.0"
    }

    val known: List<Known> = listOf(
        Known("CC-BY-4.0", "CC BY 4.0", "Namensnennung", "Attribution", "licenses/by/4.0/"),
        Known("CC-BY-SA-4.0", "CC BY-SA 4.0", "Namensnennung, Weitergabe unter gleichen Bedingungen", "Attribution-ShareAlike", "licenses/by-sa/4.0/"),
        Known("CC-BY-ND-4.0", "CC BY-ND 4.0", "Namensnennung, keine Bearbeitungen", "Attribution-NoDerivatives", "licenses/by-nd/4.0/"),
        Known("CC-BY-NC-4.0", "CC BY-NC 4.0", "Namensnennung, nicht kommerziell", "Attribution-NonCommercial", "licenses/by-nc/4.0/"),
        Known("CC-BY-NC-SA-4.0", "CC BY-NC-SA 4.0", "Namensnennung, nicht kommerziell, Weitergabe unter gleichen Bedingungen", "Attribution-NonCommercial-ShareAlike", "licenses/by-nc-sa/4.0/"),
        Known("CC-BY-NC-ND-4.0", "CC BY-NC-ND 4.0", "Namensnennung, nicht kommerziell, keine Bearbeitungen", "Attribution-NonCommercial-NoDerivatives", "licenses/by-nc-nd/4.0/"),
        Known("CC0-1.0", "CC0 1.0", "gemeinfrei", "public domain", "publicdomain/zero/1.0/")
    )

    fun known(id: String?): Known? {
        val trimmed = id?.trim() ?: return null
        return known.firstOrNull { it.id.equals(trimmed, ignoreCase = true) }
    }

    fun label(id: String?): String {
        if (id == null) return "Alle Rechte vorbehalten"
        return known(id)?.short ?: id
    }

    fun statement(id: String?, language: String, link: Boolean = true): String {
        val german = isGerman(language)
        if (id == null) return if (german) "Alle Rechte vorbehalten." else "All rights reserved."
        val license = known(id) ?: return (if (german) "Lizenz: " else "License: ") + id
        val address = license.url(language)
        val tail = if (link) ": <$address>" else ": $address"
        return if (license.isPublicDomain) {
            (if (german) "Gemeinfrei nach ${license.short}" else "Dedicated to the public domain under ${license.short}") + tail
        } else {
            (if (german) "Lizenz: ${license.short} (${license.german})" else "License: ${license.short} (${license.english})") + tail
        }
    }

    fun isGerman(language: String): Boolean = language.lowercase().startsWith("de")
}
