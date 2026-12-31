package io.github.mario2712.locus.domain.places

/**
 * Schrift von Ortsnamen: Städte sollen in lateinischer Schrift erscheinen. Fehlt ein deutscher Name
 * (z. B. kleine bulgarische Dörfer), wird Kyrillisch transliteriert („Мралино“ → „Mralino“).
 */
object Scripts {

    /** Nur lateinische Buchstaben (inkl. Umlaute/Akzente), Ziffern und Satzzeichen. */
    fun isLatin(text: String): Boolean = text.none { it.isLetter() && Character.UnicodeScript.of(it.code) != Character.UnicodeScript.LATIN }

    fun hasCyrillic(text: String): Boolean = text.any { Character.UnicodeScript.of(it.code) == Character.UnicodeScript.CYRILLIC }

    /** Kyrillisch → Lateinisch (bulgarische Umschrift, ergänzt um russische/ukrainische/serbische Buchstaben). */
    fun transliterate(text: String): String {
        val out = StringBuilder()
        text.forEachIndexed { i, ch ->
            val lower = ch.lowercaseChar()
            val latin = CYRILLIC[lower] ?: run { out.append(ch); return@forEachIndexed }
            if (latin.isEmpty()) return@forEachIndexed
            val upper = ch.isUpperCase()
            // Großbuchstabe am Wortanfang: nur erster Buchstabe groß („Щ“ → „Sht“), im Wort ganz groß lassen.
            val nextUpper = text.getOrNull(i + 1)?.isUpperCase() == true
            out.append(
                when {
                    !upper -> latin
                    nextUpper -> latin.uppercase()
                    else -> latin.replaceFirstChar { it.uppercaseChar() }
                },
            )
        }
        return out.toString()
    }

    private val CYRILLIC: Map<Char, String> = mapOf(
        'а' to "a", 'б' to "b", 'в' to "v", 'г' to "g", 'д' to "d", 'е' to "e", 'ж' to "zh", 'з' to "z",
        'и' to "i", 'й' to "y", 'к' to "k", 'л' to "l", 'м' to "m", 'н' to "n", 'о' to "o", 'п' to "p",
        'р' to "r", 'с' to "s", 'т' to "t", 'у' to "u", 'ф' to "f", 'х' to "h", 'ц' to "ts", 'ч' to "ch",
        'ш' to "sh", 'щ' to "sht", 'ъ' to "a", 'ь' to "y", 'ю' to "yu", 'я' to "ya",
        // Russisch, Ukrainisch, Serbisch, Mazedonisch
        'ё' to "yo", 'ы' to "y", 'э' to "e", 'є' to "ye", 'і' to "i", 'ї' to "yi", 'ґ' to "g",
        'ђ' to "dj", 'ј' to "j", 'љ' to "lj", 'њ' to "nj", 'ћ' to "c", 'џ' to "dz", 'ѓ' to "gj", 'ќ' to "kj", 'ѕ' to "dz",
    )
}
