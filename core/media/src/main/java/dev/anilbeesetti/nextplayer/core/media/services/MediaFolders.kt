package dev.anilbeesetti.nextplayer.core.media.services

import dev.anilbeesetti.nextplayer.core.common.extensions.prettyName
import java.io.File

/** Groups videos by the folder that directly holds them. */
internal fun List<MediaVideo>.toMediaFolders(): List<MediaFolder> =
    groupBy { File(it.path).parentFile }.mapNotNull { (folder, folderVideos) ->
        folder?.let {
            MediaFolder(
                path = it.path,
                name = it.prettyName,
                dateModified = folderVideos.maxOfOrNull { video -> video.dateModified } ?: 0L,
                totalSize = folderVideos.sumOf { video -> video.size },
                totalDuration = folderVideos.sumOf { video -> video.duration },
                videosCount = folderVideos.size,
                foldersCount = 0,
            )
        }
    }

/**
 * Summarizes the folder at [path] from all videos under it, or returns null when it holds none.
 */
internal fun List<MediaVideo>.toMediaFolder(
    path: String,
    fallbackDateModified: Long,
): MediaFolder? {
    if (isEmpty()) return null
    val folderFile = File(path)
    val directVideos = filter { File(it.path).parent == path }
    val directSubfolders = mapNotNull { video ->
        File(video.path).parentFile?.walkUp()?.firstOrNull { it.parent == path }
    }.distinctBy { it.path }

    return MediaFolder(
        path = folderFile.path,
        name = folderFile.prettyName,
        dateModified = maxOfOrNull { it.dateModified } ?: fallbackDateModified,
        totalSize = sumOf { it.size },
        totalDuration = sumOf { it.duration },
        videosCount = directVideos.size,
        foldersCount = directSubfolders.size,
    )
}

/** Walks up the directory tree from this file's parent to the root. */
private fun File.walkUp() = generateSequence(seed = parentFile) { it.parentFile }
