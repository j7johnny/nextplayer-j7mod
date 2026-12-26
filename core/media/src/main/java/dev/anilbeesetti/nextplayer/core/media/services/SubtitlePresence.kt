package dev.anilbeesetti.nextplayer.core.media.services

import dev.anilbeesetti.nextplayer.core.common.extensions.isSubtitleForVideo
import dev.anilbeesetti.nextplayer.core.common.extensions.subtitleExtensions
import java.io.File
import java.util.concurrent.ConcurrentHashMap

/**
 * Tells which videos have a subtitle file with their name beside them. Each folder is read once
 * and read again only after it changes.
 */
internal class SubtitlePresence {
    private class FolderEntry(val modified: Long, val subtitleNames: List<String>) {
        // Per video name: whether a subtitle was found by name when the listing had none.
        val probed = ConcurrentHashMap<String, Boolean>()
    }

    private val folders = ConcurrentHashMap<String, FolderEntry>()

    fun mark(videos: List<MediaVideo>): List<MediaVideo> = videos.map { video ->
        val hasSubtitleFile = hasSubtitleFile(video)
        if (hasSubtitleFile ==
            video.hasSubtitleFile
        ) {
            video
        } else {
            video.copy(hasSubtitleFile = hasSubtitleFile)
        }
    }

    private fun hasSubtitleFile(video: MediaVideo): Boolean {
        val folder = File(video.parentPath)
        val entry = folderEntry(folder)
        if (entry.subtitleNames.any {
                isSubtitleForVideo(
                    video.title,
                    it,
                )
            }
        ) {
            return true
        }
        if (entry.subtitleNames.isNotEmpty()) return false
        // Shared storage can hide subtitle files from a folder listing but still open them by name.
        return entry.probed.getOrPut(video.title) {
            val mediaName = video.title.substringBeforeLast('.')
            subtitleExtensions.any {
                File(
                    folder,
                    "$mediaName.$it",
                ).isFile
            }
        }
    }

    private fun folderEntry(folder: File): FolderEntry {
        val modified = folder.lastModified()
        folders[folder.path]?.takeIf { it.modified == modified }?.let { return it }
        val subtitleNames = folder.list()?.filter {
            it.substringAfterLast(
                '.',
                missingDelimiterValue = "",
            ).lowercase() in subtitleExtensions
        }.orEmpty()
        return FolderEntry(
            modified,
            subtitleNames,
        ).also { folders[folder.path] = it }
    }
}
