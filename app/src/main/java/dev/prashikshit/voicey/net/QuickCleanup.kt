package dev.prashikshit.voicey.net

import dev.prashikshit.voicey.data.Correction

/**
 * Local polish for short dictations, which skip the cleanup model to save a network round trip.
 * It only removes spoken fillers, applies the user's learned corrections and fixes the first
 * letter's case; it never rewrites wording.
 */
internal object QuickCleanup {
    /** Short enough that the cleanup model adds latency for little gain. */
    const val MAX_WORDS = 8

    fun isShort(raw: String): Boolean = WORD.findAll(raw).count() in 1..MAX_WORDS

    fun clean(raw: String, corrections: List<Correction>, textBefore: String): String {
        var text = FILLER.replace(raw, " ")
        for (correction in corrections) {
            val wrong = correction.wrong.trim()
            // Applied without any model judging the sentence, so only distinctive words qualify:
            // never numbers or one- or two-letter words, which change meaning everywhere.
            if (wrong.count(Char::isLetter) < 3 || wrong.any(Char::isDigit)) continue
            text = Regex("(?<![\\p{L}\\p{N}])${Regex.escape(wrong)}(?![\\p{L}\\p{N}])", RegexOption.IGNORE_CASE)
                .replace(text) { correction.right }
        }
        text = text.replace(Regex("\\s+"), " ").replace(Regex("\\s+([,.!?;:])"), "$1")
            .trim().trimStart(',', ';', ':').trim()
        if (text.isEmpty()) return text
        // Continuing a sentence already in the field keeps its case; otherwise start capitalized.
        val continues = textBefore.isNotBlank() && textBefore.trimEnd().last() !in ".!?\n"
        return if (continues) text else text.replaceFirstChar { it.titlecase() }
    }

    private val WORD = Regex("[\\p{L}\\p{N}']+")
    private val FILLER = Regex(
        "(?i)(?<![\\p{L}\\p{N}])(um+|uh+|uhm+|erm+|er|ah+|hmm+|mm+)(?![\\p{L}\\p{N}])[,.]?",
    )
}
