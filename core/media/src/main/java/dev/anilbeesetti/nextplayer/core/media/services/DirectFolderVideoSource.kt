package dev.anilbeesetti.nextplayer.core.media.services

import android.content.Context
import android.database.Cursor
import android.net.Uri
import android.provider.DocumentsContract
import android.provider.DocumentsContract.Document
import android.util.LruCache
import dev.anilbeesetti.nextplayer.core.common.di.DiQualifiers
import dev.anilbeesetti.nextplayer.core.common.extensions.isSubtitleForVideo
import dev.anilbeesetti.nextplayer.core.datastore.datasource.AppPreferencesDataSource
import io.github.anilbeesetti.nextlib.mediainfo.MediaInfoBuilder
import java.io.File
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.shareIn
import kotlinx.coroutines.flow.transformLatest
import kotlinx.coroutines.withContext
import kotlinx.coroutines.yield
import org.koin.core.annotation.Named
import org.koin.core.annotation.Single

/**
 * Lists videos in folders the user picked through the system folder picker.
 *
 * These folders are read directly instead of through MediaStore, so videos stay listed even when
 * the folder holds a .nomedia file that hides it from galleries and other apps. The .nomedia file
 * is left in place. Files that Android does not classify as video, such as RMVB, are listed too.
 */
@Single(binds = [])
class DirectFolderVideoSource(
    private val context: Context,
    appPreferences: AppPreferencesDataSource,
    @Named(DiQualifiers.APPLICATION_SCOPE) applicationScope: CoroutineScope,
    @Named(DiQualifiers.IO_DISPATCHER) private val ioDispatcher: CoroutineDispatcher,
) {
    private data class MetadataKey(val uri: Uri, val size: Long, val modified: Long)
    private data class VideoMetadata(val duration: Long, val width: Int, val height: Int)

    private val metadataCache = LruCache<MetadataKey, VideoMetadata>(512)
    private val rescans = MutableSharedFlow<Unit>(replay = 1).apply { tryEmit(Unit) }

    /** Videos in every picked folder and its subfolders; emitted again once durations are read. */
    @OptIn(ExperimentalCoroutinesApi::class)
    val videos: Flow<List<MediaVideo>> = combine(
        appPreferences.preferences.map { it.directScanFolders }.distinctUntilChanged(),
        rescans,
    ) { folders, _ -> folders }
        .transformLatest { folders ->
            val scanned = folders.flatMap { scanTree(Uri.parse(it)) }.distinctBy { it.path }
            emit(scanned)
            if (scanned.none { it.needsMetadata }) return@transformLatest
            emit(
                scanned.map { video ->
                    yield()
                    video.withMetadata()
                },
            )
        }
        .flowOn(ioDispatcher)
        .shareIn(
            scope = applicationScope,
            started = SharingStarted.WhileSubscribed(
                stopTimeoutMillis = 5_000,
                replayExpirationMillis = 0,
            ),
            replay = 1,
        )

    /** Reads the picked folders again, for example after a pull to refresh. */
    fun rescan() {
        rescans.tryEmit(Unit)
    }

    /** Finds a video in a picked folder by its document URI. */
    suspend fun findVideo(uri: Uri): MediaVideo? = withContext(ioDispatcher) {
        val documentId = runCatching { DocumentsContract.getDocumentId(uri) }.getOrNull()
            ?: return@withContext null
        runCatching {
            context.contentResolver.query(
                uri,
                PROJECTION,
                null,
                null,
                null,
            )?.use { cursor ->
                if (!cursor.moveToFirst()) return@use null
                cursor.toMediaVideo(
                    uri,
                    documentId,
                )?.withMetadata()
            }
        }.getOrNull()
    }

    private fun scanTree(treeUri: Uri): List<MediaVideo> {
        if (treeUri.authority != EXTERNAL_STORAGE_DOCUMENTS_AUTHORITY) return emptyList()
        val rootId = runCatching { DocumentsContract.getTreeDocumentId(treeUri) }.getOrNull()
            ?: return emptyList()
        val videos = mutableListOf<MediaVideo>()
        val pending = ArrayDeque(listOf(rootId))
        while (pending.isNotEmpty()) {
            val parentId = pending.removeFirst()
            val childrenUri = DocumentsContract.buildChildDocumentsUriUsingTree(
                treeUri,
                parentId,
            )
            // A revoked permission or a removed SD card leaves this folder out until it returns.
            val cursor = runCatching {
                context.contentResolver.query(
                    childrenUri,
                    PROJECTION,
                    null,
                    null,
                    null,
                )
            }.getOrNull() ?: continue
            val folderVideos = mutableListOf<MediaVideo>()
            val fileNames = mutableListOf<String>()
            cursor.use {
                val idIndex = it.getColumnIndexOrThrow(Document.COLUMN_DOCUMENT_ID)
                val mimeIndex = it.getColumnIndexOrThrow(Document.COLUMN_MIME_TYPE)
                val nameIndex = it.getColumnIndexOrThrow(Document.COLUMN_DISPLAY_NAME)
                while (it.moveToNext()) {
                    val documentId = it.getString(idIndex) ?: continue
                    if (it.getString(mimeIndex) == Document.MIME_TYPE_DIR) {
                        pending.add(documentId)
                        continue
                    }
                    it.getString(nameIndex)?.let(fileNames::add)
                    val documentUri = DocumentsContract.buildDocumentUriUsingTree(
                        treeUri,
                        documentId,
                    )
                    it.toMediaVideo(
                        documentUri,
                        documentId,
                    )?.let(folderVideos::add)
                }
            }
            folderVideos.mapTo(videos) { video ->
                video.copy(
                    hasSubtitleFile = fileNames.any {
                        isSubtitleForVideo(
                            video.title,
                            it,
                        )
                    },
                )
            }
        }
        return videos
    }

    private fun Cursor.toMediaVideo(uri: Uri, documentId: String): MediaVideo? {
        val name = getString(getColumnIndexOrThrow(Document.COLUMN_DISPLAY_NAME)) ?: return null
        val mimeType = getString(getColumnIndexOrThrow(Document.COLUMN_MIME_TYPE))
        if (!isVideoDocument(
                name,
                mimeType,
            )
        ) {
            return null
        }
        val path = externalStorageDocumentPath(documentId) ?: return null
        val sizeIndex = getColumnIndexOrThrow(Document.COLUMN_SIZE)
        val modifiedIndex = getColumnIndexOrThrow(Document.COLUMN_LAST_MODIFIED)
        // MediaStore dates are in seconds.
        val modifiedSeconds = if (isNull(modifiedIndex)) 0L else getLong(modifiedIndex) / 1000
        return MediaVideo(
            // Negative ids cannot collide with MediaStore row ids.
            id = -1L - (uri.toString().hashCode().toLong() and 0x7fffffffL),
            uri = uri,
            path = path,
            title = name,
            parentPath = File(path).parent ?: "/",
            displayName = name,
            duration = 0L,
            size = if (isNull(sizeIndex)) 0L else getLong(sizeIndex),
            width = 0,
            height = 0,
            dateModified = modifiedSeconds,
            dateAdded = modifiedSeconds,
        )
    }

    private val MediaVideo.needsMetadata: Boolean
        get() = duration <= 0 || width <= 0 || height <= 0

    private fun MediaVideo.withMetadata(): MediaVideo {
        val key = MetadataKey(
            uri,
            size,
            dateModified,
        )
        val metadata = metadataCache.get(key) ?: probeMetadata(key) ?: return this
        return copy(
            duration = metadata.duration,
            width = metadata.width,
            height = metadata.height,
        )
    }

    private fun probeMetadata(key: MetadataKey): VideoMetadata? = try {
        context.contentResolver.openFileDescriptor(
            key.uri,
            "r",
        )?.use { descriptor ->
            val info = MediaInfoBuilder().from(descriptor).build() ?: return@use null
            try {
                VideoMetadata(
                    duration = info.duration.coerceAtLeast(0),
                    width = info.videoStream?.frameWidth ?: 0,
                    height = info.videoStream?.frameHeight ?: 0,
                ).also {
                    metadataCache.put(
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

    private companion object {
        val PROJECTION = arrayOf(
            Document.COLUMN_DOCUMENT_ID,
            Document.COLUMN_DISPLAY_NAME,
            Document.COLUMN_MIME_TYPE,
            Document.COLUMN_SIZE,
            Document.COLUMN_LAST_MODIFIED,
        )
    }
}
