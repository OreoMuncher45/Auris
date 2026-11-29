package com.music.bitchord.data.listentogether

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

/**
 * What counts as an invite. Anything that is not the public URL shape must be refused outright
 * rather than half-parsed: a join is an action taken on someone else's behalf.
 */
class JamInviteTest {

    @Test
    fun `it reads the code out of an invite url`() {
        assertEquals("ABC123", JamInvite.parse("${JamInvite.ORIGIN}/invite/ABC123"))
    }

    @Test
    fun `a code is normalised to upper case`() {
        assertEquals("ABC123", JamInvite.parse("${JamInvite.ORIGIN}/invite/abc123"))
    }

    @Test
    fun `the scheme and host may be in any case`() {
        // QR codes often carry URLs upper-cased; this used to fall through and
        // the desktop field kept the first six letters, "HTTPSB".
        assertEquals("ABC123", JamInvite.parse("HTTPS://BITCHORD.KUSHAGRASINGH.IN/INVITE/ABC123"))
        assertEquals("ABC123", JamInvite.parse("Https://BitChord.kushagrasingh.in/invite/abc123"))
    }

    @Test
    fun `query and fragment are ignored`() {
        assertEquals("ABC123", JamInvite.parse("${JamInvite.ORIGIN}/invite/ABC123?utm=x"))
        assertEquals("ABC123", JamInvite.parse("${JamInvite.ORIGIN}/invite/ABC123#top"))
    }

    @Test
    fun `another host is not an invite even with the same path`() {
        assertNull(JamInvite.parse("https://example.com/invite/ABC123"))
    }

    @Test
    fun `plain http is refused`() {
        assertNull(JamInvite.parse("http://bitchord.kushagrasingh.in/invite/ABC123"))
    }

    @Test
    fun `a wrong-length code is refused`() {
        assertNull(JamInvite.parse("${JamInvite.ORIGIN}/invite/ABC12"))
        assertNull(JamInvite.parse("${JamInvite.ORIGIN}/invite/ABC1234"))
    }

    @Test
    fun `rubbish is refused rather than guessed at`() {
        assertNull(JamInvite.parse(null))
        assertNull(JamInvite.parse(""))
        assertNull(JamInvite.parse("ABC123"))
    }

    @Test
    fun `a built url round-trips`() {
        assertEquals("ZZ99QQ", JamInvite.parse(JamInvite.url("zz99qq")))
    }

    @Test
    fun `a non-ascii character that upper-cases into ascii is refused, not normalised`() {
        // "ß" upper-cases to "SS", the "ﬁ" ligature to "FI", the long s "ſ" to "S".
        assertNull(JamInvite.parse("${JamInvite.ORIGIN}/invite/\u00DFabcde"))
        assertNull(JamInvite.parse("${JamInvite.ORIGIN}/invite/\u00DFabcd"))
        assertNull(JamInvite.parse("${JamInvite.ORIGIN}/invite/\uFB01abcd"))
        assertNull(JamInvite.parse("${JamInvite.ORIGIN}/invite/\u017Fabcde"))
    }

    @Test
    fun `the origin matches case-insensitively in ascii only`() {
        // Kotlin's ignoreCase alone would match the long s to "s" and the Kelvin sign to "k".
        assertNull(JamInvite.parse("http\u017F://bitchord.kushagrasingh.in/invite/ABC123"))
        assertNull(JamInvite.parse("https://bitchord.\u212Aushagrasingh.in/invite/ABC123"))
    }

    @Test
    fun `code accepts exactly six ascii letters and digits`() {
        assertEquals("AB12CD", JamInvite.code("ab12cd"))
        assertNull(JamInvite.code("AB12C"))
        assertNull(JamInvite.code("AB12CDE"))
        assertNull(JamInvite.code("AB-2CD"))
        assertNull(JamInvite.code("\u212AB12CD"))
    }

    @Test
    fun `only ascii letters and digits make a code`() {
        // Upper-case letters outside A–Z, and digits from other scripts, are refused once normalised.
        assertNull(JamInvite.parse("${JamInvite.ORIGIN}/invite/\u00C9ABCDE"))
        assertNull(JamInvite.parse("${JamInvite.ORIGIN}/invite/\u0661\u0662ABCD"))
        assertNull(JamInvite.parse("${JamInvite.ORIGIN}/invite/\u00E9abcde"))
        assertEquals("AB12CD", JamInvite.parse("${JamInvite.ORIGIN}/invite/ab12cd"))
    }
}
