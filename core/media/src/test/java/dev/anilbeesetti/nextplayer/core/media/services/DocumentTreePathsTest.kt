package dev.anilbeesetti.nextplayer.core.media.services

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class DocumentTreePathsTest {

    @Test
    fun mapsStorageDocumentIdsToPaths() {
        assertEquals(
            "/storage/emulated/0/Movies/Private",
            externalStorageDocumentPath("primary:Movies/Private"),
        )
        assertEquals(
            "/storage/emulated/0",
            externalStorageDocumentPath("primary:"),
        )
        assertEquals(
            "/storage/1A2B-3C4D/Videos/a.rmvb",
            externalStorageDocumentPath("1A2B-3C4D:Videos/a.rmvb"),
        )
        assertEquals(
            "/storage/emulated/0/Documents/Clips",
            externalStorageDocumentPath("home:Clips"),
        )
    }

    @Test
    fun rejectsIdsWithoutAVolume() {
        assertNull(externalStorageDocumentPath("12345"))
    }

    @Test
    fun listsVideosThatAndroidDoesNotClassifyAsVideo() {
        assertTrue(
            isVideoDocument(
                "movie.rmvb",
                "application/vnd.rn-realmedia-vbr",
            ),
        )
        assertTrue(
            isVideoDocument(
                "clip.RM",
                null,
            ),
        )
        assertTrue(
            isVideoDocument(
                "clip.bin",
                "video/mp4",
            ),
        )
        assertFalse(
            isVideoDocument(
                ".nomedia",
                "application/octet-stream",
            ),
        )
        assertFalse(
            isVideoDocument(
                "cover.jpg",
                "image/jpeg",
            ),
        )
    }
}
