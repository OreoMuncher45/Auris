package com.music.bitchord.data.lyrics

import kotlin.math.PI
import kotlin.math.exp
import kotlin.math.max
import kotlin.math.min

/**
 * One word of a line, with the stretch of the song it is sung over.
 *
 * Apple's TTML splits long words into syllables. The word is still the unit
 * the line is laid out, lifted and lit in — "e" and "nough" are one word on
 * screen — so [startMs] is the first syllable's start and [endMs] the last
 * one's end. But the syllables keep their own timing in [syllables], and the
 * sweep follows those: "e" is clipped and "nough" is held, and a wipe spread
 * evenly over the pair runs ahead of the first half and behind the second.
 *
 * Empty for a word nobody split, which is most of them — the word is then its
 * own single syllable.
 */
data class LyricWord(
    val startMs: Long,
    val endMs: Long,
    val text: String,
    val syllables: List<LyricSyllable> = emptyList(),
) {
    /**
     * How many of [text]'s characters have been sung at [positionMs], as a
     * fraction. Each syllable fills its own characters over its own time, and
     * a pause between two of them rests on the boundary rather than creeping
     * into the next one before it is sung.
     */
    fun charsSungAt(positionMs: Long): Float {
        if (positionMs <= startMs) return 0f
        if (positionMs >= endMs) return text.length.toFloat()
        if (syllables.isEmpty()) {
            val span = (endMs - startMs).coerceAtLeast(1L)
            return (positionMs - startMs).toFloat() / span * text.length
        }
        for (syllable in syllables) {
            if (positionMs < syllable.startMs) return syllable.startChar.toFloat()
            if (positionMs < syllable.endMs) {
                val span = (syllable.endMs - syllable.startMs).coerceAtLeast(1L)
                val through = (positionMs - syllable.startMs).toFloat() / span
                return syllable.startChar + through * (syllable.endChar - syllable.startChar)
            }
        }
        return text.length.toFloat()
    }

    /**
     * This word with every character [drop] matches taken out of its text, and
     * the syllables moved to keep covering the same letters. Null if nothing
     * is left.
     */
    fun withoutChars(drop: (Char) -> Boolean): LyricWord? {
        if (text.none(drop)) return this
        // Where each old offset lands once the dropped characters are gone.
        val moved = IntArray(text.length + 1)
        val kept = StringBuilder()
        text.forEachIndexed { index, char ->
            moved[index] = kept.length
            if (!drop(char)) kept.append(char)
        }
        moved[text.length] = kept.length
        val lead = kept.indexOfFirst { !it.isWhitespace() }.takeIf { it >= 0 } ?: return null
        val trimmed = kept.toString().trim()
        val parts = syllables.map {
            LyricSyllable(
                startMs = it.startMs,
                endMs = it.endMs,
                startChar = (moved[it.startChar] - lead).coerceAtLeast(0),
                endChar = (moved[it.endChar] - lead).coerceAtMost(trimmed.length),
            )
        }
        return copy(text = trimmed, syllables = LyricSyllable.normalized(parts, trimmed.length))
    }
}

/**
 * One separately timed piece of a [LyricWord]: the characters [startChar]
 * until [endChar] of the word's text, sung from [startMs] to [endMs].
 */
data class LyricSyllable(
    val startMs: Long,
    val endMs: Long,
    val startChar: Int,
    val endChar: Int,
) {
    companion object {
        /**
         * Tidies a word's syllables, as a parser collected them, into what
         * [LyricWord.charsSungAt] expects: in order, end to end with no
         * characters between them, and covering the whole of a
         * [length]-character word. Punctuation hanging off the last syllable
         * belongs to it, and an untimed apostrophe between two goes to the
         * first.
         *
         * Empty when there is nothing to split — one syllable is just the word.
         */
        fun normalized(parts: List<LyricSyllable>, length: Int): List<LyricSyllable> {
            val usable = parts
                .filter { it.endChar > it.startChar && it.startChar < length }
                .sortedBy { it.startChar }
            if (usable.size < 2) return emptyList()
            return usable.mapIndexed { index, part ->
                LyricSyllable(
                    startMs = part.startMs,
                    endMs = maxOf(part.startMs, part.endMs),
                    startChar = if (index == 0) 0 else part.startChar,
                    endChar = usable.getOrNull(index + 1)?.startChar ?: length,
                )
            }
        }
    }
}

/**
 * Which side of the panel a line is sung from.
 *
 * A duet is written in TTML as a `ttm:agent` per line, and Apple lays the two
 * voices out on opposite sides so a call-and-response reads as two people
 * rather than one long verse. [Start] is the default and the only side a
 * single-voice song ever uses — see `TtmlLyrics` for how the sides are worked
 * out from the agents, which is not simply "one agent per side".
 */
enum class LyricAlignment { Start, End }

/**
 * One synced line. [timeMs] is when it starts; a blank [text] is an
 * instrumental stretch — LRC files mark those with a bare timestamp.
 *
 * [words] is populated only by the providers that carry word-level timing
 * (BetterLyrics, LyricsPlus, SimpMusic's rich sync). LRCLIB has none, so a
 * line from there highlights whole; see [isWordSynced].
 *
 * [sungUntilMs] is the line's own end where a line-synced provider states one,
 * which is what lets an interlude be told apart from a slowly sung line.
 *
 * [background] is the answering vocal — the "(ooh)" or the echoed half-phrase
 * a second voice sings over the lead. It is a line in its own right, with its
 * own stamp and its own words, because that is what it is: it starts partway
 * through the line it answers and routinely runs past the *next* line's stamp.
 * Run into [text] it dragged the sweep along with it, and the cursor — which
 * takes the last line whose stamp has passed — moved on before the bracket had
 * been sung, so the tail of the line was skipped. Kept apart it draws
 * underneath the lead on its own clock. Never nested: a background line's own
 * [background] is always null.
 */
data class LyricLine(
    val timeMs: Long,
    val text: String,
    val words: List<LyricWord> = emptyList(),
    val sungUntilMs: Long? = null,
    val background: LyricLine? = null,
    val alignment: LyricAlignment = LyricAlignment.Start,
    /** Display-only translation: drive its sweep and bloom from the original vocal. */
    val timingSource: LyricLine? = null,
) {
    val isGap: Boolean get() = text.isEmpty()

    val isWordSynced: Boolean get() = words.isNotEmpty()

    /**
     * Whether this line carries any timing: a start past zero, word timings,
     * or a stated end. A synced first line can start at 0, so its start alone
     * can't tell it from a plain line.
     */
    val isTimed: Boolean get() = timeMs > 0L || isWordSynced || sungUntilMs != null

    /**
     * Where each of [words] sits in [text], as character ranges.
     *
     * Walked from where the last one ended rather than searched from the start,
     * so a word repeated in the line lines up with its own occurrence — the
     * same walk [revealedChars] does, kept once because the rise reads it on
     * every frame of the line being sung rather than once as it passes.
     */
    val wordSpans: List<IntRange> by lazy(LazyThreadSafetyMode.NONE) {
        var offset = 0
        words.map { word ->
            val start = text.indexOf(word.text, offset).takeIf { it >= 0 } ?: offset
            val end = start + word.text.length
            offset = end
            start until end
        }
    }

    /**
     * Where each separately timed piece of the line sits in [text]: a word's
     * syllables where the provider split it, the word itself where it did not.
     * The sweep crosses each of these at a steady pace of its own.
     */
    val sweepSpans: List<IntRange> by lazy(LazyThreadSafetyMode.NONE) {
        words.flatMapIndexed { index, word ->
            val span = wordSpans[index]
            if (word.syllables.isEmpty()) {
                listOf(span)
            } else {
                word.syllables.map { (span.first + it.startChar) until (span.first + it.endChar) }
            }
        }
    }

    /**
     * Whether anything on this line is off the floor at [positionMs].
     *
     * Two comparisons, so the lines that are not being sung — which is every
     * line but one, on every frame — settle the question without walking their
     * words to find out that none of them have moved.
     */
    fun isLifted(positionMs: Long): Boolean {
        val first = words.firstOrNull() ?: return false
        if (positionMs <= first.startMs) return false
        // A word animated letter by letter runs on past the ordinary fall — its
        // last letter only starts moving as the word ends. Stopping at the fall
        // would drop that letter back to the line mid-swell.
        return positionMs < words.last().endMs + RISE_MS || isGrowing(positionMs)
    }

    /**
     * The stretch of the song over which anything drawn for this line moves —
     * the sweep, the lift and its settle, a held word's letters — from
     * [animatesFromMs] to [animatesUntilMs]. Before it the line is drawn
     * unsung, after it sung and at rest, and either way exactly the same on
     * every frame.
     *
     * Which is what lets a line outside it stop listening to the clock. Every
     * line on screen reading it redrew on every frame of playback — and the
     * blur on the lines away from the playing one then had to be worked out
     * again each time, for a picture that had not changed.
     */
    val animatesFromMs: Long by lazy(LazyThreadSafetyMode.NONE) {
        minOf(timeMs, words.firstOrNull()?.startMs ?: timeMs)
    }

    /** See [animatesFromMs]. */
    val animatesUntilMs: Long by lazy(LazyThreadSafetyMode.NONE) {
        val settled = words.lastOrNull()?.let { it.endMs + RISE_MS.toLong() } ?: endMs
        val grown = growingWords.maxOfOrNull { it.restsAtMs } ?: Long.MIN_VALUE
        maxOf(endMs, settled, grown)
    }

    /**
     * How far the word covering [positionMs] has lifted, 0..1.
     *
     * A word rises as it is sung and then *stays* lifted for the rest of the
     * line — am-lyrics holds a sung word's `translateY(--char-rise-y)` and only
     * releases it once the line stops being the active one. So the descent is
     * not per-word: [lineSettle] brings the whole line down together, handover
     * to the next.
     *
     * How high a word goes is set by how long it is held — see [liftHeight]:
     * patter barely leaves the line and a carried note goes all the way up.
     */
    fun wordLift(index: Int, positionMs: Long): Float {
        val word = words.getOrNull(index) ?: return 0f
        val riseMs = (word.endMs - word.startMs).toFloat().coerceIn(RISE_MIN_MS, RISE_MS)
        val rising = ((positionMs - word.startMs) / riseMs).coerceIn(0f, 1f)
        return liftHeight(word) * min(smooth(rising), lineSettle(positionMs))
    }

    /**
     * Whether anything actually told us when the singing stops, rather than
     * only when it starts. Word timings carry it, and so does a provider that
     * stamps the line's own end ([sungUntilMs]).
     *
     * The distance to the next line's stamp is *not* evidence of an end: that
     * distance is the line's own slot, and on a line-synced source it is
     * routinely ten seconds for a line sung over all ten of them.
     */
    val hasKnownEnd: Boolean get() = words.isNotEmpty() || sungUntilMs != null

    /**
     * When the last word finishes — or the line's own end where the provider
     * gave one, or [timeMs] when nothing did. Check [hasKnownEnd] before
     * reading a silence out of this.
     *
     * The answering vocal counts: it is still this line being sung, and it
     * regularly holds a note past the lead's last word. Measured without it, a
     * break would be found in the middle of a line that is still going.
     */
    val endMs: Long
        get() {
            val lead = words.lastOrNull()?.endMs ?: sungUntilMs ?: timeMs
            return maxOf(lead, background?.endMs ?: lead)
        }

    /**
     * How far through the line the singing has got, 0..1, as a fractional
     * index into [text]. The sweep reveals up to this character.
     *
     * Within a word it interpolates across that word's own span, so a held
     * note draws slowly and a rattled-off one snaps. Whitespace between two
     * words is credited to the gap between them: it fills as the singer moves
     * on rather than jumping ahead of the next word's first letter.
     */
    fun revealedChars(positionMs: Long): Float {
        timingSource?.let { source ->
            if (source.text.isEmpty()) return 0f
            return (source.revealedChars(positionMs) / source.text.length)
                .coerceIn(0f, 1f) * text.length
        }
        if (words.isEmpty()) return if (positionMs >= timeMs) text.length.toFloat() else 0f
        var offset = 0
        words.forEachIndexed { index, word ->
            // Where this word sits in [text]. Built by walking rather than
            // searching, so a word repeated in the line still lines up.
            val start = text.indexOf(word.text, offset).takeIf { it >= 0 } ?: offset
            val end = start + word.text.length
            if (positionMs < word.startMs) return start.toFloat()
            if (positionMs < word.endMs) return start + word.charsSungAt(positionMs)
            // Past this word: the trailing space fills over the pause before
            // the next one, so the highlight keeps creeping instead of resting
            // on the word's last letter.
            val next = words.getOrNull(index + 1)
            if (next != null && positionMs < next.startMs) {
                val gapStart = text.indexOf(next.text, end).takeIf { it >= 0 } ?: end
                val pause = (next.startMs - word.endMs).coerceAtLeast(1L)
                val through = (positionMs - word.endMs).toFloat() / pause
                return end + through * (gapStart - end)
            }
            offset = end
        }
        return text.length.toFloat()
    }

    /**
     * How much of a word's lift is left at [positionMs] — its full [liftHeight]
     * while the line is being sung, easing to 0 with the whole line once its
     * last word has passed. Carries the height so a letter-by-letter word comes
     * to rest at exactly the lift [wordLift] hands it over to.
     *
     * Split out of [wordLift] because a word animated letter by letter has its
     * own way up but settles back down the same way every other word does —
     * together, at the line boundary.
     */
    fun wordFall(index: Int, positionMs: Long): Float {
        val word = words.getOrNull(index) ?: return 0f
        return liftHeight(word) * lineSettle(positionMs)
    }

    /**
     * How far the whole line has come back down, 1 while it is being sung to 0 a
     * [RISE_MS] after its last word. Words rise one by one and hold; they fall
     * together, which is the handover to the next line.
     */
    private fun lineSettle(positionMs: Long): Float {
        val last = words.lastOrNull()?.endMs ?: endMs
        val falling = (1f - (positionMs - last) / RISE_MS).coerceIn(0f, 1f)
        return smooth(falling)
    }

    /**
     * The words held long enough to be worth animating letter by letter.
     *
     * A word carried for a second and a half is the one moment in a line where
     * there is time to see anything happen to it, and drawing it the same as
     * the syllables either side wastes that: it is what makes a held note in
     * "golden hour" read as a pause in the highlight rather than as the singer
     * holding on. Each letter of one swells, lifts and lights in turn — see
     * [GrowingWord] for the shape of it.
     *
     * Rare by design. Most lines have none at all and pay a walk of their words
     * once, on the first frame they are drawn.
     */
    val growingWords: List<GrowingWord> by lazy(LazyThreadSafetyMode.NONE) {
        words.mapIndexedNotNull { index, word ->
            if (word.canGrow()) GrowingWord(index, word) else null
        }
    }

    /** The letter-by-letter treatment for word [index], where it has earned one. */
    fun growingAt(index: Int): GrowingWord? =
        growingWords.firstOrNull { it.index == index }

    /**
     * Whether any word on this line is mid-flight at [positionMs]. Answered
     * without touching the words themselves, so the lines that have no held
     * word — which is most of them — settle it in a comparison.
     */
    fun isGrowing(positionMs: Long): Boolean = growingWords.any {
        positionMs >= it.startMs && positionMs <= it.restsAtMs
    }
}

/**
 * One word held long enough to be animated a letter at a time.
 *
 * This is am-lyrics' character-emphasis motion ([LyricMotion.ts]'s
 * `getCharacterFrames`), transcribed into plain arithmetic. Each letter is a
 * critically-damped spring driven by an *envelope* — `springProgress(t) ·
 * (1 − springProgress(t − hold))` — that rises and falls around the moment the
 * letter is sung, so a glyph briefly fans away from the middle of the word,
 * lifts, and scales, then settles. There is no plateau: the movement is a
 * transient as each syllable lands, not a swell held open.
 *
 * Letters are staggered by [delayMs] each, and the whole treatment is gated on
 * how long the word is held ([emphasis] grows over the second after a full
 * second, and the glow over the half-second after that), so a quick word barely
 * moves and a carried note opens right out.
 */
class GrowingWord internal constructor(
    /** Which of the line's words this is. */
    val index: Int,
    word: LyricWord,
) {
    val startMs: Long = word.startMs
    val endMs: Long = word.endMs

    private val chars: Int = word.text.length
    private val durationS: Double = ((endMs - startMs).coerceAtLeast(1L)) / 1000.0
    private val holdS: Double = 2.0 * durationS / chars
    private val responseS: Double = min(3.0, durationS)
    /** How much of the emphasis this hold has earned: nothing under a second, all of it by two. */
    private val emphasis: Float = (durationS - 1.0).coerceIn(0.0, 1.0).toFloat()
    /** How far a letter's own glow is carried: 0 under a second and a half, up to 0.45 by two. */
    private val glowMax: Float = (0.45 * ((durationS - 1.0) / 0.5).coerceIn(0.0, 1.0)).toFloat()
    private val spanDurationMs: Long = max(holdS + responseS * 2.0, 0.0)
        .let { (it * 1000.0).toLong().coerceAtLeast(1L) }

    /** Each letter starts this far after the one before it. */
    private val delayMs: Long = ((durationS * 1000.0 / chars) * 0.35).coerceAtMost(350.0).toLong()

    /** When the last letter's move is done, so the row can stop listening to the clock. */
    val restsAtMs: Long

    init {
        val last = (chars - 1).coerceAtLeast(0).toLong() * delayMs + spanDurationMs
        restsAtMs = startMs + last
    }

    /**
     * Where letter [charIndex] is at [positionMs], written into [into].
     *
     * [CharGrowth.shift] comes back in ems (a share of the font size, applied by
     * the caller), [CharGrowth.rise] as a multiple of the ordinary sung-word
     * lift, and [CharGrowth.bloom] 0..1 for the letter's own glow.
     */
    fun sampleInto(charIndex: Int, positionMs: Long, into: CharGrowth) {
        // Letters ahead of the wave sit at the line floor; a finished letter
        // comes to rest at the same lift every sung word carries, so it blends
        // with its neighbours once the transient has passed.
        val elapsedMs = (positionMs - startMs) - (charIndex + 1L) * delayMs
        if (elapsedMs <= 0L) {
            into.scale = 1f
            into.shift = 0f
            into.rise = 0f
            into.bloom = 0f
            return
        }
        if (elapsedMs >= spanDurationMs) {
            into.scale = 1f
            into.shift = 0f
            into.rise = 1f
            into.bloom = 0f
            return
        }
        val t = elapsedMs / 1000.0
        val up = springProgress(t, responseS).toFloat()
        val down = springProgress(t - holdS, responseS).toFloat()
        val env = up * (1f - down)
        into.scale = 1f + CHAR_EMPHASIS_SCALE * emphasis * env
        into.shift = (charIndex - (chars - 1) / 2f) * CHAR_EMPHASIS_FAN * emphasis * env
        // The rise is the resting sung-word lift ([up] easing to 1) plus the
        // transient emphasis bump on top of it.
        into.rise = (up + CHAR_EMPHASIS_LIFT * emphasis * env).coerceIn(0f, CHAR_RISE_CEILING)
        into.bloom = glowMax * env
    }
}

/** Where one letter of a [GrowingWord] is, filled in by [GrowingWord.sampleInto]. */
class CharGrowth {
    /** Swell, about the letter's own centre. 1 is the letter as laid out. */
    var scale: Float = 1f

    /** Lean away from the middle of the word, in ems. */
    var shift: Float = 0f

    /** Lift, in multiples of the ordinary sung-word rise. */
    var rise: Float = 0f

    /** Bloom, 0..1, at its own peak partway up rather than at the top. */
    var bloom: Float = 0f
}

/** How long a word takes to rise, and to settle back down once it is past. */
private const val RISE_MS = 700f

/** The quickest a word ever rises: a 90 ms syllable snapping up reads as a twitch. */
private const val RISE_MIN_MS = 250f

/**
 * How far up a word goes, as a share of the full lift, from how long it is held.
 *
 * A word sung in [LIFT_QUICK_MS] or less only nudges up by [LIFT_FLOOR]; one
 * held for [LIFT_HELD_MS] or more goes the whole way. Eased between the two, so
 * the words of an ordinary line differ from one another by a little rather than
 * falling into "up" and "not up".
 */
private fun liftHeight(word: LyricWord): Float {
    val held = (word.endMs - word.startMs).toFloat()
    val through = ((held - LIFT_QUICK_MS) / (LIFT_HELD_MS - LIFT_QUICK_MS)).coerceIn(0f, 1f)
    return LIFT_FLOOR + (1f - LIFT_FLOOR) * smooth(through)
}

private const val LIFT_QUICK_MS = 150f
private const val LIFT_HELD_MS = 900f
private const val LIFT_FLOOR = 0.25f

/** Ease in and out of the ends, so the lift has no corners on it. */
private fun smooth(fraction: Float) = fraction * fraction * (3f - 2f * fraction)

/**
 * Whether this word is held long enough, and is short enough, to be animated a
 * letter at a time.
 *
 * This is am-lyrics' `characterMotionMode` for a Latin word: emphasis is earned
 * by a hold of at least a second over a word of seven characters or fewer, and
 * the treatment scales with the hold inside [GrowingWord] rather than a set of
 * per-length gates.
 *
 * Scripts whose letters are not laid out side by side independently are left
 * alone — Han, kana and Hangul draw as blocks, and right-to-left scripts join
 * up, so moving one letter of a word would come apart rather than swell. A
 * hyphenated word is really two words and would break at the hyphen.
 */
private fun LyricWord.canGrow(): Boolean {
    val length = text.length
    if (length == 0 || length > GROW_MAX_CHARS) return false
    if ('-' in text || text.any { it.isBlockScript() || it.isJoinedScript() }) return false
    return endMs - startMs >= GROW_MIN_HELD_MS
}

/**
 * am-lyrics' critically-damped unit step response ([LyricMotion.ts]'s
 * `springProgress`): the exact closed form of a mass-one spring, omega = 2 pi /
 * [response], so no frame integration is needed. Rises towards 1 and flattens
 * there without overshooting — a word that settles rather than bounces.
 */
private fun springProgress(timeS: Double, responseS: Double): Double {
    if (timeS <= 0.0) return 0.0
    val phase = (2.0 * PI * timeS) / max(0.001, responseS)
    return 1.0 - (1.0 + phase) * exp(-phase)
}

private fun Char.isBlockScript(): Boolean =
    this in '一'..'鿿' || this in '぀'..'ゟ' ||
        this in '゠'..'ヿ' || this in '가'..'힯'

private fun Char.isJoinedScript(): Boolean =
    this in '֐'..'ࣿ'

/** Longest word worth animating a letter at a time; past this it reads as a ripple. */
private const val GROW_MAX_CHARS = 7

/** How long a word has to be held before its letters earn the treatment (am-lyrics' floor). */
private const val GROW_MIN_HELD_MS = 1_000L

/** The most a letter scales at full emphasis, and the fan and lift it reaches at the same peak. */
private const val CHAR_EMPHASIS_SCALE = 0.1f
private const val CHAR_EMPHASIS_FAN = 0.05f
private const val CHAR_EMPHASIS_LIFT = 0.75f

/** The resting sung-word lift is 1; the transient bump on top is held under this ceiling. */
private const val CHAR_RISE_CEILING = 1.6f
