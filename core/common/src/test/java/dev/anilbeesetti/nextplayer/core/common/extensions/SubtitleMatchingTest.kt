package dev.anilbeesetti.nextplayer.core.common.extensions

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class SubtitleMatchingTest {

    @Test
    fun matchesTheVideoNameWithAnySubtitleExtension() {
        for (subtitle in listOf(
            "Movie.srt",
            "Movie.ass",
            "Movie.SSA",
            "movie.Vtt",
            "Movie.ttml",
            "Movie.dfxp",
            "Movie.zh-TW.srt",
            "Movie.chs.ass",
        )) {
            assertTrue(
                subtitle,
                isSubtitleForVideo(
                    "Movie.rmvb",
                    subtitle,
                ),
            )
        }
    }

    @Test
    fun ignoresOtherNamesAndNonSubtitleFiles() {
        for (file in listOf(
            "Movie 2.srt",
            "Movies.srt",
            "Movie.jpg",
            "Movie.nfo",
            "Movie.rmvb",
            "Other.srt",
        )) {
            assertFalse(
                file,
                isSubtitleForVideo(
                    "Movie.rmvb",
                    file,
                ),
            )
        }
    }

    @Test
    fun keepsDotsInTheVideoName() {
        assertTrue(
            isSubtitleForVideo(
                "Show.S01E02.mkv",
                "Show.S01E02.srt",
            ),
        )
        assertFalse(
            isSubtitleForVideo(
                "Show.S01E02.mkv",
                "Show.S01E03.srt",
            ),
        )
    }

    @Test
    fun ordersExactNamesFirstThenTaggedNames() {
        val names = listOf(
            "Movie.zh-TW.srt",
            "Movie.ass",
            "Movie.en.srt",
            "Movie.srt",
        )
        assertEquals(
            listOf(
                "Movie.srt",
                "Movie.ass",
                "Movie.en.srt",
                "Movie.zh-TW.srt",
            ),
            names.sortedWith(subtitleNameOrder("Movie.mp4")),
        )
    }
}
