package com.music.bitchord.data.unreleased

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * The directory of artists with an unreleased tracker.
 *
 * The directory is a CSV published by somebody else, so the two things that
 * can go wrong are reading it (quoted commas, quoted quotes, blank lines) and
 * matching it (names that are not spelled the way YouTube Music spells them).
 */
class UnreleasedDirectoryTest {

    private val csv = """
        name,url,credit,links_work,updated,best
        Kanye West,12nGHPPh5dVTfLuBLVQYzC3QgPxKfvp-jgCoNccvEasM,"Nicole, Edideaur",1,1,true
        Playboi Carti,1ivoRJskby8zykhH_szifY4a1HIQCTnVh6c2WfIfMbkM,"Playboi ""Balint"", realgangshit",1,1,false
        Pusha T [Alt #3],19wsRrbQxQ7sz-LhkEYUlKIcVFvXdcG1hvT58zEY03sA,"thainglorious1",0,0,false
        Frank Ocean,franktracker.net,,1,0,true
    """.trimIndent()

    @Test
    fun theDirectoryIsRead() {
        val artists = UnreleasedDirectory.parseArtistsCsv(csv)

        assertEquals(4, artists.size)
        val kanye = artists.first()
        assertEquals("Kanye West", kanye.name)
        assertEquals("12nGHPPh5dVTfLuBLVQYzC3QgPxKfvp-jgCoNccvEasM", kanye.trackerId)
        assertTrue(kanye.linksWork)
        assertTrue(kanye.updated)
        assertTrue(kanye.best)
    }

    @Test
    fun aQuotedCreditWithCommasAndQuotesDoesNotBreakTheRow() {
        val artists = UnreleasedDirectory.parseArtistsCsv(csv)

        val carti = artists.first { it.name == "Playboi Carti" }
        assertEquals("1ivoRJskby8zykhH_szifY4a1HIQCTnVh6c2WfIfMbkM", carti.trackerId)
        assertFalse(carti.best)
        assertEquals(4, artists.size)
    }

    @Test
    fun aMissingColumnIsReadAsNotThere() {
        val artists = UnreleasedDirectory.parseArtistsCsv(csv)

        val frank = artists.first { it.name == "Frank Ocean" }
        assertEquals("franktracker.net", frank.trackerId)
        assertTrue(frank.linksWork)
        assertFalse(frank.updated)
    }

    @Test
    fun aNameIsMatchedByWhatItIsCalled() {
        assertEquals("kanyewest", UnreleasedDirectory.normalize("Kanye West"))
        assertEquals("pushat", UnreleasedDirectory.normalize("Pusha T [Alt #3]"))
        assertEquals("aaprocky", UnreleasedDirectory.normalize("A\$AP Rocky"))
    }

    @Test
    fun aSearchFindsTheArtistAndNothingElse() {
        val artists = UnreleasedDirectory.parseArtistsCsv(csv)

        val found = UnreleasedDirectory.search(artists, "kanye")

        assertEquals(listOf("Kanye West"), found.map { it.name })
    }

    @Test
    fun aSearchIsNotSentToTheDirectoryWhenNothingWasTyped() {
        val artists = UnreleasedDirectory.parseArtistsCsv(csv)

        assertTrue(UnreleasedDirectory.search(artists, "").isEmpty())
        assertTrue(UnreleasedDirectory.search(artists, "   ").isEmpty())
    }

    @Test
    fun aPartialNameFindsTheArtist() {
        val artists = UnreleasedDirectory.parseArtistsCsv(csv)

        val found = UnreleasedDirectory.search(artists, "carti")

        assertEquals(listOf("Playboi Carti"), found.map { it.name })
    }

    @Test
    fun theMainTrackerIsChosenOverAnAlternativeOne() {
        val artists = listOf(
            UnreleasedArtist("Kanye West", "alt", linksWork = true, updated = true, best = false),
            UnreleasedArtist("Kanye West (evil larp)", "main", linksWork = true, updated = true, best = true),
        )

        val found = UnreleasedDirectory.match(artists, "Kanye West")

        assertEquals("main", found?.trackerId)
    }

    @Test
    fun anArtistWithNoTrackerIsNotMatched() {
        val artists = UnreleasedDirectory.parseArtistsCsv(csv)

        assertNull(UnreleasedDirectory.match(artists, "Nobody At All"))
    }

    @Test
    fun aTrackerThatIsADomainIsStillATracker() {
        val artists = UnreleasedDirectory.parseArtistsCsv(csv)

        val frank = UnreleasedDirectory.match(artists, "Frank Ocean")

        assertEquals("franktracker.net", frank?.trackerId)
    }

    @Test
    fun aDirectoryNoteIsNotPartOfTheArtistsName() {
        assertEquals("Kanye West", UnreleasedDirectory.displayName("Kanye West (yetracker.net)"))
        assertEquals("Pusha T", UnreleasedDirectory.displayName("Pusha T [Alt #3]"))
        assertEquals("Frank Ocean", UnreleasedDirectory.displayName("Frank Ocean"))
        assertEquals("Death Grips", UnreleasedDirectory.displayName("Death Grips [Alt]"))
    }
}
