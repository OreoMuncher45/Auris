package com.music.bitchord.dsp

import org.junit.Assert.assertEquals
import org.junit.Test

class JamesDspPresetsTest {

    /**
     * The archive carries Android's own SharedPreferences XML, so the two
     * directions must agree on the element type for every value.  A float read
     * back as a string would break the engine's parameter lookup.
     */
    @Test
    fun `serialized preferences parse back with the same types`() {
        val values = mapOf<String, Any>(
            "eq_enable" to true,
            "eq_bands" to "25.0;40.0;63.0",
            "limiter_threshold" to -0.1f,
            "limiter_release" to 60f,
            "granularity" to 3,
            "timestamp" to 123456789L,
            "tags" to setOf("one", "two"),
        )

        val parsed = JamesDspPresets.parsePrefs(JamesDspPresets.serializePrefs(values))

        assertEquals(true, parsed["eq_enable"])
        assertEquals("25.0;40.0;63.0", parsed["eq_bands"])
        assertEquals(-0.1f, parsed["limiter_threshold"] as Float, 0.0001f)
        assertEquals(60f, parsed["limiter_release"] as Float, 0.0001f)
        assertEquals(3, parsed["granularity"])
        assertEquals(123456789L, parsed["timestamp"])
        assertEquals(setOf("one", "two"), parsed["tags"])
    }

    @Test
    fun `parses the file android writes for a preset`() {
        val xml = """
            <?xml version='1.0' encoding='utf-8' standalone='yes' ?>
            <map>
                <boolean name="bass_enable" value="true" />
                <float name="bass_max_gain" value="5.0" />
                <int name="stereowide_mode" value="60" />
                <string name="bs2b_crossfeed_mode">2</string>
                <string name="geq_nodes">GraphicEQ: 20 -3.0; 20000 2.0;</string>
            </map>
        """.trimIndent()

        val parsed = JamesDspPresets.parsePrefs(xml.toByteArray())

        assertEquals(true, parsed["bass_enable"])
        assertEquals(5f, parsed["bass_max_gain"] as Float, 0.0001f)
        assertEquals(60, parsed["stereowide_mode"])
        assertEquals("2", parsed["bs2b_crossfeed_mode"])
        assertEquals("GraphicEQ: 20 -3.0; 20000 2.0;", parsed["geq_nodes"])
    }

    @Test
    fun `xml special characters survive a round trip`() {
        val text = "a < b & c > d \"quoted\" 'single'"
        val parsed = JamesDspPresets.parsePrefs(
            JamesDspPresets.serializePrefs(mapOf("key" to text)),
        )
        assertEquals(text, parsed["key"])
    }
}