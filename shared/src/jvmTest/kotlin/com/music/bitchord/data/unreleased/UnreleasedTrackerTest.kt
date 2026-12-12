package com.music.bitchord.data.unreleased

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * The tracker API's answers, read.
 *
 * The API is somebody else's and its rows are laid out for a website rather
 * than for an app, so what matters here is that the two shapes it answers in
 * — eras with rows, and flat rows — both become the same list of tracks, and
 * that a track without a link is still a track.
 */
class UnreleasedTrackerTest {

    @Test
    fun theTabsAreRead() {
        val meta = UnreleasedTracker.parseMeta(
            """
            {
              "lastUpdated": "2026-12-12T13:27:48.218Z",
              "name": "Playboi Carti Tracker [MAIN]",
              "tabs": {
                "main": { "gid": "0", "count": 1662 },
                "released": { "gid": "81595546", "count": 402 },
                "stems": { "gid": "495336364", "count": 1894 }
              }
            }
            """.trimIndent(),
        )

        assertEquals("Playboi Carti Tracker [MAIN]", meta.name)
        assertEquals("2026-12-12T13:27:48.218Z", meta.lastUpdated)
        assertEquals(3, meta.tabs.size)
        // The biggest tab first, so the unreleased rows are the ones offered.
        assertEquals("stems", meta.tabs.first().slug)
    }

    @Test
    fun theUnreleasedTabIsTheOneCalledMain() {
        val meta = UnreleasedTracker.parseMeta(
            """
            {
              "name": "A tracker",
              "tabs": {
                "released": { "gid": "2", "count": 402 },
                "main": { "gid": "1", "count": 1662 },
                "recent": { "gid": "3", "count": 10 }
              }
            }
            """.trimIndent(),
        )

        assertEquals("main", meta.unreleasedTab?.slug)
        assertEquals("1", meta.unreleasedTab?.gid)
    }

    @Test
    fun aTrackerWithoutAMainTabFallsBackToItsBiggest() {
        val meta = UnreleasedTracker.parseMeta(
            """
            {
              "name": "A tracker",
              "tabs": {
                "rammstein": { "gid": "9", "count": 213 },
                "misc": { "gid": "8", "count": 12 }
              }
            }
            """.trimIndent(),
        )

        assertEquals("rammstein", meta.unreleasedTab?.slug)
    }

    @Test
    fun theRowsOfAnEraAreRead() {
        val page = UnreleasedTracker.parseTab(
            """
            {
              "name": "Frank Ocean Tracker",
              "tab": { "name": "🎵 Unreleased", "slug": "main", "gid": "44489322" },
              "eras": [
                {
                  "name": "Broken Glass",
                  "cover_art": "https://franktracker.net/assets/cover",
                  "tracks": [
                    {
                      "name": { "raw": "Screensaver", "title": "Screensaver" },
                      "notes": "A track from the unreleased EP.",
                      "track_length": "?:??",
                      "leak_date": "Jan 9, 2024",
                      "available_length": "Snippet",
                      "quality": "High Quality",
                      "links": [ { "url": "https://pillows.su/f/abc" } ]
                    }
                  ]
                }
              ]
            }
            """.trimIndent(),
        )

        assertEquals("Frank Ocean Tracker", page.trackerName)
        assertEquals("🎵 Unreleased", page.tabName)
        assertEquals(1, page.tracks.size)
        val track = page.tracks.first()
        assertEquals("Screensaver", track.title)
        assertEquals("Broken Glass", track.era)
        assertEquals("https://franktracker.net/assets/cover", track.eraCover)
        assertEquals("Jan 9, 2024", track.leakDate)
        assertEquals("Snippet", track.availableLength)
        assertEquals(listOf("https://pillows.su/f/abc"), track.links)
    }

    @Test
    fun theCreditsUnderATitleAreKept() {
        val page = UnreleasedTracker.parseTab(
            """
            {
              "name": "A tracker",
              "eras": [
                {
                  "name": "An era",
                  "tracks": [
                    {
                      "name": {
                        "raw": "10 in a Benz\n(with Go Getters)",
                        "title": "10 in a Benz",
                        "credits": [ "(with Go Getters)" ]
                      },
                      "links": []
                    }
                  ]
                }
              ]
            }
            """.trimIndent(),
        )

        val track = page.tracks.first()
        assertEquals("10 in a Benz", track.title)
        assertEquals(listOf("(with Go Getters)"), track.credits)
        assertTrue(track.links.isEmpty())
    }

    @Test
    fun flatRowsAreReadAsWell() {
        val page = UnreleasedTracker.parseTab(
            """
            {
              "name": "A flat tracker",
              "tracks": [
                {
                  "name": { "title": "A song" },
                  "era": "An era",
                  "links": [ { "url": "https://example.com/a" } ]
                }
              ]
            }
            """.trimIndent(),
        )

        assertEquals(1, page.tracks.size)
        assertEquals("A song", page.tracks.first().title)
        assertEquals("An era", page.tracks.first().era)
    }

    @Test
    fun aRowWithoutALinkIsStillATrack() {
        val page = UnreleasedTracker.parseTab(
            """
            {
              "name": "A tracker",
              "eras": [
                {
                  "name": "An era",
                  "tracks": [
                    { "name": { "title": "Never released" }, "links": [] }
                  ]
                }
              ]
            }
            """.trimIndent(),
        )

        assertNotNull(page.tracks.firstOrNull())
        assertTrue(page.tracks.first().links.isEmpty())
    }

    @Test
    fun theNamesTheTrackerGivesItsTabsAreRead() {
        val page = UnreleasedTracker.parseTab(
            """
            {
              "name": "A tracker",
              "tab": { "name": "Unreleased", "slug": "main", "gid": "1" },
              "tabs": [
                { "name": "Unreleased", "slug": "main", "gid": "1" },
                { "name": "Stems", "slug": "stems", "gid": "2" }
              ],
              "eras": []
            }
            """.trimIndent(),
        )

        assertEquals("Unreleased", page.tabNames["main"])
        assertEquals("Stems", page.tabNames["stems"])
    }

    @Test
    fun anAnswerThatIsNotTheExpectedShapeIsEmptyRatherThanACrash() {
        val meta = UnreleasedTracker.parseMeta("{}")
        val page = UnreleasedTracker.parseTab("{}")

        assertTrue(meta.tabs.isEmpty())
        assertNull(meta.unreleasedTab)
        assertTrue(page.tracks.isEmpty())
    }
}
