package dev.anilbeesetti.nextplayer.core.common.extensions

import android.content.Context
import android.net.Uri
import android.provider.DocumentsContract
import android.provider.DocumentsContract.Document
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * Finds subtitles next to a video opened from a folder the user picked in the system folder
 * picker, through that folder's read grant. File paths cannot be used there: the folder may hold
 * a .nomedia file, and shared storage does not let the app list subtitle files by path.
 */
suspend fun Context.getTreeDocumentSubtitles(
    videoUri: Uri,
    excludeSubsList: List<Uri> = emptyList(),
): List<Uri> = withContext(Dispatchers.IO) {
    if (!videoUri.isExternalStorageDocument || !DocumentsContract.isTreeUri(videoUri)) {
        return@withContext emptyList()
    }
    val documentId = runCatching { DocumentsContract.getDocumentId(videoUri) }.getOrNull()
        ?: return@withContext emptyList()
    // External storage ids look like "primary:Movies/Clips/video.mp4".
    val videoName = documentId.substringAfterLast('/').substringAfterLast(':')
    val parentId = if ('/' in documentId) {
        documentId.substringBeforeLast('/')
    } else {
        documentId.substringBefore(':') + ":"
    }
    val childrenUri = DocumentsContract.buildChildDocumentsUriUsingTree(
        videoUri,
        parentId,
    )
    val subtitles = runCatching {
        contentResolver.query(
            childrenUri,
            arrayOf(
                Document.COLUMN_DOCUMENT_ID,
                Document.COLUMN_DISPLAY_NAME,
            ),
            null,
            null,
            null,
        )?.use { cursor ->
            buildList {
                while (cursor.moveToNext()) {
                    val id = cursor.getString(0) ?: continue
                    val name = cursor.getString(1) ?: continue
                    if (isSubtitleForVideo(
                            videoName,
                            name,
                        )
                    ) {
                        add(id to name)
                    }
                }
            }
        }
    }.getOrNull().orEmpty()
    val nameOrder = subtitleNameOrder(videoName)

    subtitles
        .sortedWith { first, second ->
            nameOrder.compare(
                first.second,
                second.second,
            )
        }
        .map { (id, _) ->
            DocumentsContract.buildDocumentUriUsingTree(
                videoUri,
                id,
            )
        }
        .filterNot { it in excludeSubsList }
}
