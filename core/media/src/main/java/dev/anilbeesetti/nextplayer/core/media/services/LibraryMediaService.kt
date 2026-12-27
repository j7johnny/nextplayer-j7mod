package dev.anilbeesetti.nextplayer.core.media.services

import android.net.Uri
import dev.anilbeesetti.nextplayer.core.common.di.DiQualifiers
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.withContext
import org.koin.core.annotation.Named
import org.koin.core.annotation.Single

/**
 * The media library: MediaStore videos plus videos in folders the user picked to scan directly
 * (see [DirectFolderVideoSource]). A video listed by both appears once, as the MediaStore entry.
 */
@Single
class LibraryMediaService(
    private val mediaStore: MediaStoreMediaService,
    private val directFolders: DirectFolderVideoSource,
    private val unindexed: UnindexedVideoSource,
    @Named(DiQualifiers.IO_DISPATCHER) private val ioDispatcher: CoroutineDispatcher,
) : MediaService {
    private val subtitles = SubtitlePresence()

    // Videos MediaStore does not list as video: picked folders first, then RMVB and the like.
    private val extraVideos: Flow<List<MediaVideo>> = combine(
        directFolders.videos,
        unindexed.videos,
    ) { direct, other -> direct.mergeWith(subtitles.mark(other)) }
        .flowOn(ioDispatcher)

    override fun observeFolders(folderPath: String?): Flow<List<MediaFolder>> =
        observeVideos(folderPath).map { it.toMediaFolders() }

    override fun observeVideos(folderPath: String?): Flow<List<MediaVideo>> = merge(
        mediaStore.observeVideos(folderPath),
        folderPath,
    )

    override fun observePickerVideos(folderPath: String?): Flow<List<MediaVideo>> = merge(
        mediaStore.observePickerVideos(folderPath),
        folderPath,
    )

    override fun observeVideoUris(): Flow<Set<String>> = combine(
        mediaStore.observeVideoUris(),
        extraVideos,
    ) { uris, extra -> uris + extra.map { it.uri.toString() } }
        .distinctUntilChanged()

    override fun observeTrashVideos(): Flow<List<MediaVideo>> = mediaStore.observeTrashVideos()

    override suspend fun fetchFolders(folderPath: String?): List<MediaFolder> =
        fetchVideos(folderPath).toMediaFolders()

    override suspend fun fetchVideos(folderPath: String?): List<MediaVideo> =
        withContext(ioDispatcher) {
            subtitles.mark(mediaStore.fetchVideos(folderPath)).mergeWith(
                extraVideos.first().under(folderPath),
            )
        }

    override suspend fun findVideo(uri: Uri): MediaVideo? =
        if (uri.authority == EXTERNAL_STORAGE_DOCUMENTS_AUTHORITY) {
            directFolders.findVideo(uri)
        } else if (UnindexedVideoSource.isFileUri(uri)) {
            unindexed.findVideo(uri)?.let { video ->
                withContext(ioDispatcher) { subtitles.mark(listOf(video)).first() }
            }
        } else {
            mediaStore.findVideo(uri)?.let { video ->
                withContext(ioDispatcher) { subtitles.mark(listOf(video)).first() }
            }
        }

    override suspend fun findFolder(path: String): MediaFolder? =
        mediaStore.findFolder(path)?.takeIf { extraVideos.first().under(path).isEmpty() }
            ?: fetchVideos(path).toMediaFolder(
                path = path,
                fallbackDateModified = 0L,
            )

    private fun merge(
        mediaStoreVideos: Flow<List<MediaVideo>>,
        folderPath: String?,
    ): Flow<List<MediaVideo>> = combine(
        mediaStoreVideos,
        extraVideos,
    ) { indexed, extra -> subtitles.mark(indexed).mergeWith(extra.under(folderPath)) }
        .flowOn(ioDispatcher)
        .distinctUntilChanged()

    private fun List<MediaVideo>.mergeWith(direct: List<MediaVideo>): List<MediaVideo> {
        if (direct.isEmpty()) return this
        val indexedPaths = mapTo(mutableSetOf()) { it.path }
        return this + direct.filter { it.path !in indexedPaths }
    }

    private fun List<MediaVideo>.under(folderPath: String?): List<MediaVideo> =
        if (folderPath == null) this else filter { it.path.startsWith("$folderPath/") }
}
