package com.erictran.sleepsounds

/** Decides, from what was said in a night's clips, which of them are dream logs. No Android code. */
object DreamFinder {
    enum class Match { YES, MAYBE, NO }

    /** A clip with speech in it. Times are of the sound itself, not of the audio saved around it. */
    data class Clip(val name: String, val startedAt: Long, val endedAt: Long, val text: String)

    /** Clips that together hold one dream, in order. */
    data class Log(val clips: List<Clip>, val match: Match) {
        val heard get() = clips.map { it.text }.filter { it.isNotBlank() }.joinToString("\n")
    }

    /** What the recogniser makes of a mumbled "dream log" as well as the real thing. */
    private val phrase = Regex("""\b(dreams?[\s-]*(log|logs|logged|blog|vlog))\b[\s,.:;!?-]*""", RegexOption.IGNORE_CASE)
    private val nearly = Regex(
        """\b(dreams?[\s-]*(lock|look|block|long|lot|lord|load|loud|law|dog|lug|leg|clog|logo)|(dream|drink|green|cream|dreamed|drum|trim|grim|jim|gene)[\s-]*(log|logs|blog))\b""",
        RegexOption.IGNORE_CASE,
    )
    private val aboutDreaming = Regex("""\bdream(s|t|ed|ing)?\b""", RegexOption.IGNORE_CASE)
    private const val MIN_WORDS_ABOUT_DREAMING = 8

    /** Speech this soon after a dream log still belongs to it. */
    private const val JOIN_WITHIN_MS = 60_000L

    fun match(text: String): Match = when {
        phrase.containsMatchIn(text) -> Match.YES
        nearly.containsMatchIn(text) -> Match.MAYBE
        aboutDreaming.containsMatchIn(text) && wordCount(text) >= MIN_WORDS_ABOUT_DREAMING -> Match.MAYBE
        else -> Match.NO
    }

    private val morning = Regex("""\b(morning|mourning)[\s,.]*dreams?[\s-]*(log|logs|logged|blog|vlog)\b""", RegexOption.IGNORE_CASE)

    /** Said as "morning dream log", to tell it from one in the middle of the night. */
    fun isMorning(heard: String) = morning.containsMatchIn(heard)

    fun wordCount(text: String) = text.split(Regex("""\s+""")).count { word -> word.any(Char::isLetterOrDigit) }

    /** What was said after "dream log", or everything if that was not heard. */
    fun dreamText(heard: String): String {
        val said = phrase.find(heard) ?: return heard.trim()
        return heard.substring(said.range.last + 1).trim().replaceFirstChar { it.uppercase() }
    }

    fun find(clips: List<Clip>): List<Log> {
        val sorted = clips.sortedBy { it.startedAt }
        val logs = mutableListOf<Log>()
        var i = 0
        while (i < sorted.size) {
            val match = match(sorted[i].text)
            if (match == Match.NO) {
                i++
                continue
            }
            // Go on through pauses, up to the last clip with words in it.
            var last = i
            var next = i + 1
            while (next < sorted.size && sorted[next].startedAt - sorted[last].endedAt <= JOIN_WITHIN_MS) {
                val nextMatch = match(sorted[next].text)
                // Saying "dream log" again starts another one; a clear one is never part of an unclear one.
                if (nextMatch == Match.YES) break
                if (wordCount(sorted[next].text) > 0) last = next
                next++
            }
            logs += Log(sorted.subList(i, last + 1).toList(), match)
            i = last + 1
        }
        return logs
    }
}
