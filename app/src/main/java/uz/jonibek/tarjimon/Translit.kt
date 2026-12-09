package uz.jonibek.tarjimon

/** O'zbek lotin <-> kirill o'girish (o'zbekcha ovoz modeli kirillcha matn kutadi). */
object Translit {

    private val latToCyr = mapOf(
        'a' to "а", 'b' to "б", 'c' to "с", 'd' to "д", 'f' to "ф", 'g' to "г", 'h' to "ҳ",
        'i' to "и", 'j' to "ж", 'k' to "к", 'l' to "л", 'm' to "м", 'n' to "н", 'o' to "о",
        'p' to "п", 'q' to "қ", 'r' to "р", 's' to "с", 't' to "т", 'u' to "у", 'v' to "в",
        'w' to "в", 'x' to "х", 'y' to "й", 'z' to "з"
    )

    private val cyrToLat = mapOf(
        'а' to "a", 'б' to "b", 'в' to "v", 'г' to "g", 'д' to "d", 'ж' to "j", 'з' to "z",
        'и' to "i", 'й' to "y", 'к' to "k", 'л' to "l", 'м' to "m", 'н' to "n", 'о' to "o",
        'п' to "p", 'р' to "r", 'с' to "s", 'т' to "t", 'у' to "u", 'ф' to "f", 'х' to "x",
        'ц' to "ts", 'ч' to "ch", 'ш' to "sh", 'щ' to "sh", 'ъ' to "'", 'ь' to "", 'ы' to "i",
        'э' to "e", 'ю' to "yu", 'я' to "ya", 'ё' to "yo", 'ў' to "o'", 'қ' to "q", 'ғ' to "g'",
        'ҳ' to "h"
    )

    private fun normApostrophes(s: String): String =
        s.replace('ʻ', '\'').replace('‘', '\'').replace('’', '\'').replace('`', '\'').replace('ʼ', '\'')

    fun hasCyrillic(s: String): Boolean = s.any { it in 'Ѐ'..'ӿ' }

    fun latinToCyrillic(input: String): String {
        val s = normApostrophes(input)
        val sb = StringBuilder(s.length)
        var i = 0
        while (i < s.length) {
            val c = s[i]
            val lower = c.lowercaseChar()
            val upper = c.isUpperCase()
            val next = if (i + 1 < s.length) s[i + 1].lowercaseChar() else '\u0000'
            val prev = if (i > 0) s[i - 1] else ' '
            val wordStart = !prev.isLetter() && prev != '\''
            var adv = 1
            var out: String = when {
                lower == 'o' && next == '\'' -> { adv = 2; "ў" }
                lower == 'g' && next == '\'' -> { adv = 2; "ғ" }
                lower == 's' && next == 'h' -> { adv = 2; "ш" }
                lower == 'c' && next == 'h' -> { adv = 2; "ч" }
                lower == 'y' && next == 'o' -> { adv = 2; "ё" }
                lower == 'y' && next == 'u' -> { adv = 2; "ю" }
                lower == 'y' && next == 'a' -> { adv = 2; "я" }
                lower == 'y' && next == 'e' && wordStart -> { adv = 2; "е" }
                lower == 'e' -> if (wordStart) "э" else "е"
                c == '\'' -> if (prev.isLetter()) "ъ" else ""
                else -> latToCyr[lower] ?: c.toString()
            }
            if (upper) out = out.uppercase()
            sb.append(out)
            i += adv
        }
        return sb.toString()
    }

    fun cyrillicToLatin(input: String): String {
        val sb = StringBuilder(input.length + 8)
        for (i in input.indices) {
            val c = input[i]
            val lower = c.lowercaseChar()
            val prev = if (i > 0) input[i - 1] else ' '
            var out: String = when {
                lower == 'е' -> if (!prev.isLetter()) "ye" else "e"
                else -> cyrToLat[lower] ?: c.toString()
            }
            if (c.isUpperCase() && out.isNotEmpty()) {
                out = out.substring(0, 1).uppercase() + out.substring(1)
            }
            sb.append(out)
        }
        return sb.toString()
    }
}
