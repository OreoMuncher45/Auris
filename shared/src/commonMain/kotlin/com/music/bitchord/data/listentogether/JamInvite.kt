package com.music.bitchord.data.listentogether

/**
 * The public invite URL for a party, and the only shape that is accepted back.
 *
 * Shared because both applications have to agree on it exactly: a link built on one and opened on
 * the other must resolve to the same code, and a link that is not this shape must be refused on
 * both rather than half-parsed into a join attempt.
 */
object JamInvite {

    const val ORIGIN = "https://bitchord.kushagrasingh.in"

    /** How many characters a party code carries. */
    const val CODE_LENGTH = 6

    /** The normalized party code, for the public invite URL shape only. */
    fun parse(value: String?): String? {
        val text = value?.trim() ?: return null
        val prefix = "$ORIGIN/invite/"
        if (text.length < prefix.length) return null
        // Case-insensitive, but ASCII only: Kotlin's ignoreCase also matches "ſ" to "s" and the
        // Kelvin sign to "k", which would let a non-ASCII spelling of the origin through.
        for (i in prefix.indices) {
            val c = text[i]
            if (c.code >= 0x80 || !c.equals(prefix[i], ignoreCase = true)) return null
        }
        // Not removePrefix: it is case-sensitive, and the check above is not.
        return code(text.substring(prefix.length).substringBefore('?').substringBefore('#'))
    }

    /**
     * [raw] as a normalized party code, or null when it is not one.
     *
     * Only A–Z, a–z and 0–9 as written: the codes the service hands out, nothing that merely
     * looks like one. Judged before upper-casing, so a non-ASCII character that upper-cases into
     * ASCII ("ß" into "SS", "ﬁ" into "FI", "ſ" into "S") is refused rather than turned into a
     * different code; ASCII upper-casing keeps the length, so the result is [CODE_LENGTH] long.
     * Every parser of an invite code goes through here, so they cannot drift apart.
     */
    fun code(raw: String): String? {
        if (raw.length != CODE_LENGTH) return null
        for (c in raw) if (c !in 'A'..'Z' && c !in 'a'..'z' && c !in '0'..'9') return null
        return raw.uppercase()
    }

    fun url(code: String): String = "$ORIGIN/invite/${code.uppercase()}"
}
