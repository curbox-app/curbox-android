package neth.iecal.curbox.blockers.uihider.script

/** Looks for whole words or phrases in any letter case, so "art" does not match "party". */
class WordMatcher(words: List<String>) {

    private val words = words.map { it.trim().lowercase() }.filter { it.isNotEmpty() }

    fun matches(text: String?): Boolean {
        if (text.isNullOrEmpty() || words.isEmpty()) return false
        val lower = text.lowercase()
        return words.any { hasWord(lower, it) }
    }

    private fun hasWord(text: String, word: String): Boolean {
        var start = text.indexOf(word)
        while (start != -1) {
            if (isWordEdge(text, start) && isWordEdge(text, start + word.length)) return true
            start = text.indexOf(word, start + 1)
        }
        return false
    }

    private fun isWordEdge(text: String, index: Int): Boolean =
        index == 0 || index == text.length || !isWordPart(text[index - 1]) || !isWordPart(text[index])

    private fun isWordPart(char: Char): Boolean = when (Character.getType(char).toByte()) {
        Character.NON_SPACING_MARK, Character.COMBINING_SPACING_MARK -> true
        else -> char.isLetterOrDigit()
    } && Character.UnicodeScript.of(char.code) !in SCRIPTS_WITHOUT_SPACES

    companion object {
        // These run words together, or glue endings onto them, so a word has no edge to look for.
        private val SCRIPTS_WITHOUT_SPACES = setOf(
            Character.UnicodeScript.HAN,
            Character.UnicodeScript.HIRAGANA,
            Character.UnicodeScript.KATAKANA,
            Character.UnicodeScript.HANGUL,
            Character.UnicodeScript.THAI,
            Character.UnicodeScript.LAO,
            Character.UnicodeScript.KHMER,
            Character.UnicodeScript.MYANMAR
        )

        /** From a script value: one word or a list of them. */
        fun of(value: Any?): WordMatcher = WordMatcher(
            if (value is List<*>) value.map(Values::stringify) else listOf(Values.stringify(value))
        )
    }
}
