package dev.anilbeesetti.nextplayer.core.common.extensions

import android.content.Context
import android.net.Uri
import androidx.core.net.toUri
import java.io.File
import java.io.IOException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

fun String.isValidFileName(): Boolean = isNotBlank() &&
    this != "." &&
    this != ".." &&
    none { it == '/' || it == '\\' || it == '\u0000' }

/** Subtitle formats the player can read from a separate file. */
val subtitleExtensions = listOf(
    "srt",
    "ssa",
    "ass",
    "vtt",
    "ttml",
    "dfxp",
)

/**
 * Whether [fileName] is a subtitle for the video named [videoName] in the same folder: the video's
 * name with any subtitle extension ("Movie.srt", "Movie.ASS"), optionally after a tag such as a
 * language ("Movie.zh-TW.srt"). Letter case is ignored.
 */
fun isSubtitleForVideo(videoName: String, fileName: String): Boolean {
    val mediaName = videoName.substringBeforeLast('.')
    val extension = fileName.substringAfterLast(
        '.',
        missingDelimiterValue = "",
    ).lowercase()
    if (extension !in subtitleExtensions) return false
    val stem = fileName.dropLast(extension.length + 1)
    return stem.equals(
        mediaName,
        ignoreCase = true,
    ) ||
        stem.startsWith(
            "$mediaName.",
            ignoreCase = true,
        )
}

/** Orders subtitle file names: exact name matches first by format, then tagged ones by name. */
fun subtitleNameOrder(videoName: String): Comparator<String> {
    val mediaName = videoName.substringBeforeLast('.')
    return compareBy(
        {
            !it.substringBeforeLast('.').equals(
                mediaName,
                ignoreCase = true,
            )
        },
        { subtitleExtensions.indexOf(it.substringAfterLast('.').lowercase()) },
        { it.lowercase() },
    )
}

suspend fun File.getSubtitles(): List<File> = withContext(Dispatchers.IO) {
    val video = this@getSubtitles
    val parentDir = video.parentFile ?: return@withContext emptyList()
    val listed = parentDir.listFiles()?.filter {
        it.isFile && isSubtitleForVideo(
            video.name,
            it.name,
        )
    }.orEmpty()
    // Shared storage can hide non-media files from a folder listing but still open them by name.
    val named = subtitleExtensions.map {
        File(
            parentDir,
            "${video.nameWithoutExtension}.$it",
        )
    }.filter { it.isFile }
    val nameOrder = subtitleNameOrder(video.name)

    (listed + named)
        .distinctBy { it.path.lowercase() }
        .sortedWith { first, second ->
            nameOrder.compare(
                first.name,
                second.name,
            )
        }
        .mapNotNull { file ->
            // Android shared storage can report a file that the app cannot open.
            try {
                file.inputStream().use { file }
            } catch (_: IOException) {
                null
            }
        }
}

suspend fun File.getLocalSubtitles(
    context: Context,
    excludeSubsList: List<Uri> = emptyList(),
): List<Uri> = withContext(Dispatchers.Default) {
    val excludeSubsPathSet = excludeSubsList.mapNotNull { context.getPath(uri = it) }.toSet()

    getSubtitles().mapNotNull { file ->
        if (file.path !in excludeSubsPathSet) {
            file.toUri()
        } else {
            null
        }
    }
}

fun String.getThumbnail(): File? {
    val filePathWithoutExtension = this.substringBeforeLast(delimiter = ".")
    val imageExtensions = listOf(
        "png",
        "jpg",
        "jpeg",
    )
    for (imageExtension in imageExtensions) {
        val file = File("$filePathWithoutExtension.$imageExtension")
        if (file.exists()) return file
    }
    return null
}

fun File.isSubtitle(): Boolean = extension.lowercase() in subtitleExtensions

fun File.deleteFiles() {
    try {
        listFiles()?.onEach { it.delete() }
    } catch (e: Exception) {
        e.printStackTrace()
    }
}

val File.prettyName: String
    get() = name.takeIf { parent != "/storage/emulated" } ?: "Internal Storage"
