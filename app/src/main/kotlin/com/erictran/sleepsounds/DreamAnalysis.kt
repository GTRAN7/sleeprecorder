package com.erictran.sleepsounds

enum class Lucid(val label: String) { YES("Yes"), NO("No"), UNKNOWN("Not said") }

/** What a dream was about. Empty lists and [Lucid.UNKNOWN] mean that nothing was said about it. */
data class DreamDetails(
    val title: String,
    val summary: String,
    val people: List<String>,
    val places: List<String>,
    val themes: List<String>,
    val lucid: Lucid,
)

/**
 * Describes a dream using only the dreamer's words: the title and summary are pieces of the text,
 * and people, places and themes are only listed when a word for them was said. It misses things,
 * but it cannot make anything up. No Android code.
 */
object DreamAnalysis {
    private const val TITLE_WORDS = 7
    private const val SUMMARY_SENTENCES = 2
    private val anyCase = RegexOption.IGNORE_CASE

    fun describe(text: String): DreamDetails {
        val sentences = sentences(text)
        val people = people(text)
        val places = places(text)
        val themes = themes(text)
        return DreamDetails(title(sentences), summary(sentences), people, places, themes, lucid(text))
    }

    private fun sentences(text: String) =
        text.split(Regex("""(?<=[.!?])\s+|\n+""")).map { it.trim() }.filter { DreamFinder.wordCount(it) > 0 }

    private val opening = Regex(
        """^((um+|uh+|so|okay|ok|well|yeah|and|like|anyway|basically|then)\b[\s,.]*)+""", anyCase,
    )
    private val dreamt = Regex(
        """^(i (just |also )?(had|have) (a|this|the|another) (really |very )?(\w+ )?dream (where|that|about|and|when)|i (just )?(dreamt|dreamed) (that|about|of)?|in (my|the|this) dream|(my|the) dream (was|is) (about|that))\b[\s,]*""",
        anyCase,
    )

    private fun title(sentences: List<String>): String {
        val candidates = sentences.map { it.replace(opening, "").replace(dreamt, "").replace(opening, "").trim() }
        val first = candidates.firstOrNull { DreamFinder.wordCount(it) >= 3 } ?: candidates.firstOrNull { it.isNotEmpty() } ?: return ""
        val words = first.trimEnd('.', '!', '?', ',').split(Regex("""\s+"""))
        var kept = words.take(TITLE_WORDS)
        // Do not stop on a word that only leads on to the next one.
        if (words.size > TITLE_WORDS) while (kept.size > 3 && kept.last().trim(',').lowercase() in LEADING_ON) kept = kept.dropLast(1)
        return kept.joinToString(" ").trimEnd(',').replaceFirstChar { it.uppercase() } + if (kept.size < words.size) "…" else ""
    }

    private val LEADING_ON = setOf(
        "a", "an", "the", "and", "but", "or", "so", "my", "his", "her", "their", "our", "this", "that", "to", "of", "in", "on", "at", "with",
        "for", "from", "into", "was", "were", "is", "i", "we", "he", "she", "they", "it", "had", "then", "like", "some",
    )

    /** The first sentence and the one that says the most, unless the dream is short enough to read whole. */
    private fun summary(sentences: List<String>): String {
        if (sentences.size <= SUMMARY_SENTENCES) return ""
        val rest = sentences.drop(1)
        val fullest = rest.maxBy { sentence ->
            3 * people(sentence).size + 3 * places(sentence).size + 2 * themes(sentence).size +
                (if (lucid(sentence) != Lucid.UNKNOWN) 6 else 0) + minOf(DreamFinder.wordCount(sentence), 20) / 5
        }
        return listOf(sentences.first(), fullest).joinToString(" ")
    }

    private val relations = Regex(
        """\b(my|our) ((?:\w+ )?)(mom|mum|mother|dad|father|parents|brother|brothers|sister|sisters|wife|husband|girlfriend|boyfriend|partner|son|daughter|kids|grandma|grandmother|grandpa|grandfather|grandparents|aunt|uncle|cousin|cousins|nephew|niece|friend|friends|best friend|roommate|neighbor|neighbour|boss|coworker|coworkers|teacher|ex|family)\b""",
        anyCase,
    )
    private val adjectives = setOf("old", "best", "little", "older", "younger", "big", "late", "dead")
    private val strangers = Regex(
        """\b(a|an|some|this|the) (man|woman|guy|girl|boy|kid|baby|stranger|doctor|police officer|cop|soldier|ghost|monster|witch|people)\b""", anyCase,
    )
    private const val NAME = """([A-Z][a-z]+(?: [A-Z][a-z]+)?)"""
    private val named = listOf(
        Regex("""\b(?:named|called|with|saw|met|told|friend|brother|sister|cousin|uncle|aunt) $NAME\b"""),
        Regex("""\b$NAME (?:said|says|told|asked|came|was there|were there|showed up|looked at)\b"""),
    )
    private val placeName = Regex("""\b(?:in|at|to|from|near|visiting) $NAME\b""")
    private val notNames = setOf(
        "I", "The", "Then", "There", "They", "He", "She", "It", "We", "You", "And", "But", "So", "My", "A", "An", "This", "That", "Someone",
        "Somebody", "Everyone", "Everybody", "Nobody", "Who", "What", "When", "Where", "People", "Christmas", "Monday", "Tuesday", "Wednesday",
        "Thursday", "Friday", "Saturday", "Sunday", "January", "February", "March", "April", "May", "June", "July", "August", "September",
        "October", "November", "December", "God", "English",
    )

    private fun people(text: String): List<String> {
        val related = relations.findAll(text).map {
            val extra = it.groupValues[2].trim().lowercase()
            val who = it.groupValues[3].lowercase()
            (if (extra in adjectives) "$extra $who" else who).replaceFirstChar(Char::uppercase)
        }
        val unknown = strangers.findAll(text).map { it.groupValues[2].lowercase().replaceFirstChar(Char::uppercase) }
        val names = named.flatMap { it.findAll(text) }.map { it.groupValues[1] }.filter { it.substringBefore(' ') !in notNames }
        return (names.asSequence() + related + unknown).distinct().toList()
    }

    private val placeWords = Regex(
        """\b(school|high school|college|university|classroom|office|work|house|home|apartment|bedroom|kitchen|bathroom|basement|attic|garden|street|city|town|village|beach|ocean|sea|lake|river|forest|woods|mountain|mountains|desert|island|park|hospital|church|store|shop|mall|supermarket|restaurant|hotel|airport|train station|bus stop|bridge|castle|prison|hallway|elevator|library|museum|theater|theatre|stadium|gym|pool|farm|cave|space|roof)\b""",
        anyCase,
    )
    // "house" in "we went to the house" is a place; "work" in "it did not work" is not.
    private val leadsToPlace = Regex("""\b(in|at|to|into|from|on|inside|outside|near|through|onto|by|around|behind|become|became|like|a|the|an)$""", anyCase)
    private val placeFillers = setOf("my", "our", "the", "a", "an", "this", "that", "some", "his", "her", "their", "old", "big", "huge", "empty", "dark", "strange", "new")

    private fun places(text: String): List<String> {
        val words = placeWords.findAll(text).filter { found ->
            val before = text.take(found.range.first).trimEnd().takeLast(60)
            if (found.value.lowercase() in setOf("home", "work", "space")) {
                before.split(' ').dropLastWhile { it.lowercase() in placeFillers }.lastOrNull()?.lowercase() in setOf("at", "to", "from", "in", "into", "went", "go", "going", "got", "outer")
            } else {
                leadsToPlace.containsMatchIn(before) || before.substringAfterLast(' ').lowercase() in placeFillers
            }
        }.map { it.value.lowercase().replaceFirstChar(Char::uppercase) }
        val names = placeName.findAll(text).map { it.groupValues[1] }.filter { it.substringBefore(' ') !in notNames }
        return (names + words).distinct().toList()
    }

    private val themeWords = listOf(
        "Flying" to """(flying|flew|fly|floating|floated|hovering)""",
        "Falling" to """(falling|fell|fall off|fell off)""",
        "Being chased" to """(chas(ed|ing)|running (away )?from|hiding from|after me)""",
        "Water" to """(water|ocean|sea|swimming|swam|drowning|flood|wave|waves|river|lake)""",
        "School or tests" to """(school|exam|class|classroom|teacher|homework)""",
        "Running late or lost" to """((was|were|am|running|too) late|missed (my|the|our)|(was|were|got|getting) lost|couldn't find|could not find)""",
        "Teeth" to """(teeth|tooth)""",
        "Animals" to """(animal|animals|dog|dogs|cat|cats|snake|snakes|spider|spiders|bird|birds|horse|horses|bear|wolf|fish|shark|lion)""",
        "Driving or travel" to """(driving|drove|car|train|bus|plane|airplane|airport|boat|ship)""",
        "Death" to """(died|dead|dying|death|funeral|killed)""",
        "Fighting" to """(fight|fighting|fought|gun|knife|shooting|attacked|war)""",
        "Being unable to move or speak" to """((couldn't|could not|can't|cannot) (move|speak|talk|scream|run|breathe))""",
        "Things changing" to """(turned into|turns into|changed into|became a|transformed)""",
        "Fear" to """(scared|afraid|terrified|scary|nightmare|frightened)""",
        "Love" to """(kiss|kissed|kissing|wedding|married|getting married|in love)""",
    ).map { (theme, words) -> theme to Regex("\\b$words\\b", anyCase) }

    private fun themes(text: String) = themeWords.filter { (_, words) -> words.containsMatchIn(text) }.map { it.first }

    private const val DREAMING = """(that )?(i was|i'm|i am|this was|this is|it was|it's|it is|this had to be|i must be) (just |only |actually |all |probably )*(dreaming|(in )?(a|my) dream)"""
    private val notLucid = Regex(
        """\b((didn't|did not|never|don't think i|do not think i) (really |ever )?(know|knew|realize|realized|realise|realised|notice|noticed) $DREAMING|(wasn't|was not|not) (a )?lucid)\b""", anyCase,
    )
    private val knew = Regex("""\b(knew|know|realized|realize|realised|realise|noticed|notice|figured out|aware|thought|told myself|remembered) $DREAMING\b""", anyCase)
    private val wasLucid = Regex("""\b((was|became|got|turned|went|been) (really |fully |kind of )?lucid|lucid dream)\b""", anyCase)
    private val awake = Regex("""\b(woke|wake|waking|awake)\b""", anyCase)

    private fun lucid(text: String): Lucid {
        if (notLucid.containsMatchIn(text)) return Lucid.NO
        if (wasLucid.containsMatchIn(text)) return Lucid.YES
        // "I woke up and realized it was a dream" is not lucid.
        return if (sentences(text).any { knew.containsMatchIn(it) && !awake.containsMatchIn(it) }) Lucid.YES else Lucid.UNKNOWN
    }

    /** How many dreams something was in. */
    data class Repeat(val what: String, val dreams: Int)

    /** What was in at least two of the dreams, most frequent first. */
    fun repeats(of: List<List<String>>): List<Repeat> =
        of.flatMap { it.distinct() }.groupingBy { it }.eachCount().filterValues { it >= 2 }
            .map { Repeat(it.key, it.value) }.sortedWith(compareByDescending<Repeat> { it.dreams }.thenBy { it.what })
}
