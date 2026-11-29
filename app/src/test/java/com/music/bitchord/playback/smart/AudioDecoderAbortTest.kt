package com.music.bitchord.playback.smart

import android.media.MediaDataSource
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * A decode that has already been abandoned must not open anything: the
 * extractor's header read goes through the source (a cache or network read),
 * and a codec is a scarce hardware slot.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = android.app.Application::class)
class AudioDecoderAbortTest {

    private class CountingSource : MediaDataSource() {
        var reads = 0
        var sizeAsked = 0
        override fun readAt(position: Long, buffer: ByteArray, offset: Int, size: Int): Int {
            reads++
            return -1
        }
        override fun getSize(): Long {
            sizeAsked++
            return 0
        }
        override fun close() = Unit
    }

    @Test
    fun anAbortedMonoDecodeNeverTouchesTheSource() {
        val source = CountingSource()
        var polls = 0
        val result = AudioDecoder.decodeRegion(source, 0.0, 30.0, abort = { polls++; true })
        assertNull(result)
        assertTrue(polls >= 1)
        assertEquals(0, source.reads)
        assertEquals(0, source.sizeAsked)
    }

    @Test
    fun anAbortedStereoDecodeNeverTouchesTheSource() {
        val source = CountingSource()
        val result = AudioDecoder.decodeRegionStereo(source, 0.0, 30.0, abort = { true })
        assertNull(result)
        assertEquals(0, source.reads)
        assertEquals(0, source.sizeAsked)
    }
}
