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
        if (!text.startsWith(prefix, ignoreCase = true)) return null
        // Not removePrefix: it is case-sensitive, and the check above is not.
        // Upper-cased before it is checked, not after: upper-casing can change a code's length
        // ("ß" becomes "SS"), so only the normalised form is what gets validated and returned.
        // Kotlin's uppercase() is locale-invariant (Locale.ROOT on the JVM).
        val code = text.substring(prefix.length).substringBefore('?').substringBefore('#').uppercase()
        // Only A–Z and 0–9: the codes the service hands out, nothing that merely looks like one.
        if (code.length != CODE_LENGTH || !code.all { it in 'A'..'Z' || it in '0'..'9' }) return null
        return code
    }

    fun url(code: String): String = "$ORIGIN/invite/${code.uppercase()}"
}
