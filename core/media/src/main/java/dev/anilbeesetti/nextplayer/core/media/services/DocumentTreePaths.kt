package dev.anilbeesetti.nextplayer.core.media.services

/** The documents provider for internal storage, SD cards and USB drives. */
const val EXTERNAL_STORAGE_DOCUMENTS_AUTHORITY = "com.android.externalstorage.documents"

private const val PRIMARY_VOLUME = "primary"
private const val PRIMARY_VOLUME_PATH = "/storage/emulated/0"

// The provider's "Documents" root.
private const val HOME_ROOT = "home"

// Video files Android does not always classify as video, such as RealMedia ("application/...").
internal val videoExtensions = setOf(
    "3gp",
    "asf",
    "avi",
    "divx",
    "f4v",
    "flv",
    "m2ts",
    "m4v",
    "mkv",
    "mov",
    "mp4",
    "mpeg",
    "mpg",
    "mts",
    "ogv",
    "rm",
    "rmvb",
    "ts",
    "vob",
    "webm",
    "wmv",
)

/**
 * Maps an external storage document id ("primary:Movies/Clips") to its file system path
 * ("/storage/emulated/0/Movies/Clips"), or null for ids that do not name a storage volume.
 */
fun externalStorageDocumentPath(documentId: String): String? {
    val volume = documentId.substringBefore(
        ':',
        missingDelimiterValue = "",
    )
    if (volume.isEmpty() || volume.contains('/')) return null
    val relativePath = documentId.substringAfter(':').trim('/')
    val root = when (volume) {
        PRIMARY_VOLUME -> PRIMARY_VOLUME_PATH
        HOME_ROOT -> "$PRIMARY_VOLUME_PATH/Documents"
        else -> "/storage/$volume"
    }
    return if (relativePath.isEmpty()) root else "$root/$relativePath"
}

/** Whether a document found in a scanned folder should be listed as a video. */
fun isVideoDocument(displayName: String, mimeType: String?): Boolean =
    mimeType?.startsWith("video/") == true ||
        displayName.substringAfterLast(
            '.',
            missingDelimiterValue = "",
        ).lowercase() in
        videoExtensions
