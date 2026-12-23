package gg.neighbor.musedive.core.wake

/**
 * Whether recognized speech contains the owner's wake phrase, on word boundaries: a plain `contains` also fires
 * inside longer words. Spaces inside the phrase are ignored, since a recognizer may write "يا لانا" as "يالانا".
 */
object PhraseMatcher {
    private val MARKS = Regex("[\\u0640\\u064B-\\u065F\\u0670]") // tatweel and diacritics
    private val SEPARATORS = Regex("[^\\p{L}\\p{N}]+")

    fun words(text: String): List<String> = text.lowercase()
        .replace(MARKS, "")
        .map {
            when (it) {
                'أ', 'إ', 'آ', 'ٱ' -> 'ا'
                'ى', 'ئ' -> 'ي'
                'ؤ' -> 'و'
                'ة' -> 'ه'
                else -> it
            }
        }
        .joinToString("")
        .split(SEPARATORS)
        .filter { it.isNotEmpty() }

    fun matches(heard: String, phrase: String): Boolean {
        val wanted = words(phrase).joinToString("")
        if (wanted.isEmpty()) return false
        val said = words(heard)
        return said.indices.any { start ->
            var joined = ""
            var i = start
            while (i < said.size && joined.length < wanted.length) joined += said[i++]
            joined == wanted
        }
    }
}
