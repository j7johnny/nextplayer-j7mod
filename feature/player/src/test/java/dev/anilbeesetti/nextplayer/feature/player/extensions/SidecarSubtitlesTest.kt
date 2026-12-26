package dev.anilbeesetti.nextplayer.feature.player.extensions

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class SidecarSubtitlesTest {

    @Test
    fun matchesPlainAndSourcePrefixedIds() {
        val id = "file:///storage/emulated/0/Movies/a.srt"
        assertTrue(isSidecarFormatId(id, id))
        assertTrue(isSidecarFormatId("1:$id", id))
    }

    @Test
    fun rejectsEmbeddedTracks() {
        val id = "file:///storage/emulated/0/Movies/a.srt"
        assertFalse(isSidecarFormatId("3", id))
        assertFalse(isSidecarFormatId("0:3", id))
        assertFalse(isSidecarFormatId("x:$id", id))
    }
}
