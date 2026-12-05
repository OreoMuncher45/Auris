package com.music.bitchord.data.spotify

import android.app.Application
import android.content.Context
import androidx.test.core.app.ApplicationProvider
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * Saving a catalogue release without downloading it.
 *
 * The card keeps a pointer to the release, not its files, so a save is
 * idempotent and a removal is the whole of "unsave" — nothing lands in the
 * downloads folder either way.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class SavedReleaseStoreTest {

    private val context: Context get() = ApplicationProvider.getApplicationContext()

    @Before
    fun clear() {
        SavedReleaseStore.init(context)
        SavedReleaseStore.releases.value.forEach { SavedReleaseStore.remove(it.browseId) }
    }

    private fun release(id: String, album: Boolean = false) = SavedRelease(
        browseId = id,
        title = "Release $id",
        subtitle = "Artist",
        thumbnailUrl = "https://img/$id",
        isAlbum = album,
    )

    @Test
    fun savingTheSameReleaseTwiceLeavesOneCard() {
        SavedReleaseStore.save(release("spotify:album:one", album = true))
        SavedReleaseStore.save(release("spotify:album:one", album = true))

        assertEquals(1, SavedReleaseStore.releases.value.size)
        assertTrue(SavedReleaseStore.contains("spotify:album:one"))
    }

    @Test
    fun aSaveSortsByKindAndLeadsWithTheNewest() {
        SavedReleaseStore.save(release("spotify:album:one", album = true))
        SavedReleaseStore.save(release("apple:playlist:two"))
        SavedReleaseStore.save(release("spotify:album:one", album = true))

        val albums = SavedReleaseStore.ofKind(album = true)
        val playlists = SavedReleaseStore.ofKind(album = false)
        assertEquals(listOf("spotify:album:one"), albums.map { it.browseId })
        assertEquals(listOf("apple:playlist:two"), playlists.map { it.browseId })
        assertEquals("spotify:album:one", SavedReleaseStore.releases.value.first().browseId)
    }

    @Test
    fun removingTakesTheCardOutAndSaysWhetherItWasThere() {
        SavedReleaseStore.save(release("apple:album:three", album = true))

        assertTrue(SavedReleaseStore.remove("apple:album:three"))
        assertFalse(SavedReleaseStore.remove("apple:album:three"))
        assertNull(SavedReleaseStore.release("apple:album:three"))
    }

    @Test
    fun aSaveSurvivesAFreshInit() {
        SavedReleaseStore.save(release("spotify:playlist:four"))

        SavedReleaseStore.init(context)

        assertTrue(SavedReleaseStore.contains("spotify:playlist:four"))
        assertEquals("Release spotify:playlist:four", SavedReleaseStore.release("spotify:playlist:four")?.title)
    }
}
