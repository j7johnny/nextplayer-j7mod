package dev.anilbeesetti.nextplayer.feature.player.extensions

import android.net.Uri
import androidx.media3.common.MediaItem
import androidx.media3.common.TrackGroup

/**
 * The URI of the subtitle file behind this track, when the track comes from a subtitle file
 * beside the video rather than from the video file itself.
 */
fun TrackGroup.sidecarSubtitleUri(subtitles: List<MediaItem.SubtitleConfiguration>): Uri? {
    val formatId = getFormat(0).id ?: return null
    return subtitles.firstOrNull {
        it.id != null && isSidecarFormatId(
            formatId,
            it.id!!,
        )
    }?.uri
}

// Merged sources can prefix a format ID with the source index ("2:content://...").
internal fun isSidecarFormatId(formatId: String, subtitleId: String): Boolean =
    formatId == subtitleId ||
        (
            formatId.substringBefore(':').toIntOrNull() != null &&
                formatId.substringAfter(':') == subtitleId
            )
