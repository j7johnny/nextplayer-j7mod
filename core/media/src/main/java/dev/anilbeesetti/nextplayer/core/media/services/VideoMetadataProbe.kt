package dev.anilbeesetti.nextplayer.core.media.services

import android.content.Context
import android.net.Uri
import android.util.LruCache
import io.github.anilbeesetti.nextlib.mediainfo.MediaInfoBuilder

/**
 * Reads duration and size for videos that MediaStore does not describe, such as files in folders
 * scanned directly or files Android does not classify as video. Results are cached per file
 * version.
 */
internal class VideoMetadataProbe(private val context: Context) {
    private data class Key(val uri: Uri, val size: Long, val modified: Long)
    private data class Metadata(val duration: Long, val width: Int, val height: Int)

    private val cache = LruCache<Key, Metadata>(512)

    fun needsMetadata(video: MediaVideo): Boolean =
        video.duration <= 0 || video.width <= 0 || video.height <= 0

    fun withMetadata(video: MediaVideo): MediaVideo {
        val key = Key(
            video.uri,
            video.size,
            video.dateModified,
        )
        val metadata = cache.get(key) ?: probe(key) ?: return video
        return video.copy(
            duration = metadata.duration,
            width = metadata.width,
            height = metadata.height,
        )
    }

    private fun probe(key: Key): Metadata? = try {
        context.contentResolver.openFileDescriptor(
            key.uri,
            "r",
        )?.use { descriptor ->
            val info = MediaInfoBuilder().from(descriptor).build() ?: return@use null
            try {
                Metadata(
                    duration = info.duration.coerceAtLeast(0),
                    width = info.videoStream?.frameWidth ?: 0,
                    height = info.videoStream?.frameHeight ?: 0,
                ).also {
                    cache.put(
                        key,
                        it,
                    )
                }
            } finally {
                info.release()
            }
        }
    } catch (_: Exception) {
        null
    }
}
