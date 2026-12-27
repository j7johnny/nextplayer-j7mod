package dev.anilbeesetti.nextplayer.core.media.services

import android.Manifest
import android.content.ContentUris
import android.content.Context
import android.content.pm.PackageManager
import android.database.ContentObserver
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import androidx.core.content.ContextCompat
import dev.anilbeesetti.nextplayer.core.common.di.DiQualifiers
import java.io.File
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.FlowPreview
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.flow.debounce
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.merge
import kotlinx.coroutines.flow.shareIn
import kotlinx.coroutines.flow.transformLatest
import kotlinx.coroutines.withContext
import kotlinx.coroutines.yield
import org.koin.core.annotation.Named
import org.koin.core.annotation.Single

/**
 * Lists video files that Android does not index as video, such as RMVB and RM.
 *
 * MediaStore files these under no media type, so the usual video permission cannot see them. They
 * are listed only once the user allows access to all files. Folders hidden by a .nomedia file stay
 * hidden; those can be added one by one as directly scanned folders instead.
 */
@Single(binds = [])
class UnindexedVideoSource(
    private val context: Context,
    @Named(DiQualifiers.APPLICATION_SCOPE) applicationScope: CoroutineScope,
    @Named(DiQualifiers.IO_DISPATCHER) private val ioDispatcher: CoroutineDispatcher,
) {
    private val metadataProbe = VideoMetadataProbe(context)
    private val rescans = MutableSharedFlow<Unit>(replay = 1).apply { tryEmit(Unit) }

    @OptIn(FlowPreview::class)
    private val fileChanges: Flow<Unit> = callbackFlow {
        val observer = object : ContentObserver(null) {
            override fun onChange(selfChange: Boolean) {
                trySend(Unit)
            }
        }
        context.contentResolver.registerContentObserver(
            FILES_URI,
            true,
            observer,
        )
        awaitClose { context.contentResolver.unregisterContentObserver(observer) }
    }.debounce(DEBOUNCE_MS)

    // Notices when the user turns all-files access on or off in system settings.
    private val accessChanges: Flow<Unit> = flow {
        var granted = hasAllFilesAccess(context)
        while (true) {
            delay(ACCESS_CHECK_MS)
            val now = hasAllFilesAccess(context)
            if (now != granted) {
                granted = now
                emit(Unit)
            }
        }
    }

    /** Unindexed videos on shared storage; emitted again once durations are read. */
    @OptIn(ExperimentalCoroutinesApi::class)
    val videos: Flow<List<MediaVideo>> = merge(
        rescans,
        fileChanges,
        accessChanges,
    ).transformLatest {
        if (!hasAllFilesAccess(context)) {
            emit(emptyList())
            return@transformLatest
        }
        val found = runCatching { query() }.getOrDefault(emptyList())
        emit(found)
        if (found.none(metadataProbe::needsMetadata)) return@transformLatest
        emit(
            found.map { video ->
                yield()
                metadataProbe.withMetadata(video)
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

    /** Reads storage again, for example after a pull to refresh or a permission change. */
    fun rescan() {
        rescans.tryEmit(Unit)
    }

    /** Finds an unindexed video by its MediaStore file URI. */
    suspend fun findVideo(uri: Uri): MediaVideo? = withContext(ioDispatcher) {
        if (!hasAllFilesAccess(context)) return@withContext null
        val id = runCatching { ContentUris.parseId(uri) }.getOrNull() ?: return@withContext null
        runCatching {
            query(
                extraSelection = "${MediaStore.Files.FileColumns._ID} = ?",
                extraArgs = listOf(id.toString()),
            ).firstOrNull()?.let(metadataProbe::withMetadata)
        }.getOrNull()
    }

    private fun query(
        extraSelection: String? = null,
        extraArgs: List<String> = emptyList(),
    ): List<MediaVideo> {
        val nameClauses = videoExtensions.joinToString(" OR ") {
            "${MediaStore.Files.FileColumns.DISPLAY_NAME} LIKE ?"
        }
        val selection = buildString {
            append("${MediaStore.Files.FileColumns.MEDIA_TYPE} != ")
            append(MediaStore.Files.FileColumns.MEDIA_TYPE_VIDEO)
            append(" AND ($nameClauses)")
            extraSelection?.let { append(" AND $it") }
        }
        val args = videoExtensions.map { "%.$it" } + extraArgs
        val hiddenFolders = HiddenFolders()
        val videos = mutableListOf<MediaVideo>()
        context.contentResolver.query(
            FILES_URI,
            PROJECTION,
            selection,
            args.toTypedArray(),
            null,
        )?.use { cursor ->
            val idIndex = cursor.getColumnIndexOrThrow(MediaStore.Files.FileColumns._ID)
            val dataIndex = cursor.getColumnIndexOrThrow(MediaStore.Files.FileColumns.DATA)
            val nameIndex = cursor.getColumnIndexOrThrow(MediaStore.Files.FileColumns.DISPLAY_NAME)
            val sizeIndex = cursor.getColumnIndexOrThrow(MediaStore.Files.FileColumns.SIZE)
            val modifiedIndex = cursor.getColumnIndexOrThrow(
                MediaStore.Files.FileColumns.DATE_MODIFIED,
            )
            val addedIndex = cursor.getColumnIndexOrThrow(MediaStore.Files.FileColumns.DATE_ADDED)
            while (cursor.moveToNext()) {
                val path = cursor.getString(dataIndex) ?: continue
                val parent = File(path).parent ?: continue
                if (hiddenFolders.isHidden(parent)) continue
                val id = cursor.getLong(idIndex)
                val name = cursor.getString(nameIndex) ?: File(path).name
                videos += MediaVideo(
                    id = id,
                    uri = ContentUris.withAppendedId(
                        FILES_URI,
                        id,
                    ),
                    path = path,
                    title = name,
                    parentPath = parent,
                    displayName = name,
                    duration = 0L,
                    size = cursor.getLong(sizeIndex),
                    width = 0,
                    height = 0,
                    dateModified = cursor.getLong(modifiedIndex),
                    dateAdded = cursor.getLong(addedIndex),
                )
            }
        }
        return videos
    }

    /** Remembers which folders a .nomedia file or a dot-folder hides, for one scan. */
    private class HiddenFolders {
        private val known = mutableMapOf<String, Boolean>()

        fun isHidden(folder: String): Boolean = known.getOrPut(folder) {
            val file = File(folder)
            file.name.startsWith(".") ||
                File(
                    file,
                    ".nomedia",
                ).exists() ||
                (file.parent?.let(::isHidden) ?: false)
        }
    }

    companion object {
        private const val DEBOUNCE_MS = 1_000L
        private const val ACCESS_CHECK_MS = 3_000L
        private val FILES_URI: Uri = MediaStore.Files.getContentUri("external")
        private val PROJECTION = arrayOf(
            MediaStore.Files.FileColumns._ID,
            MediaStore.Files.FileColumns.DATA,
            MediaStore.Files.FileColumns.DISPLAY_NAME,
            MediaStore.Files.FileColumns.SIZE,
            MediaStore.Files.FileColumns.DATE_MODIFIED,
            MediaStore.Files.FileColumns.DATE_ADDED,
        )

        /** Whether MediaStore shows this app files that are not indexed as media. */
        fun hasAllFilesAccess(context: Context): Boolean =
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                Environment.isExternalStorageManager()
            } else {
                ContextCompat.checkSelfPermission(
                    context,
                    Manifest.permission.READ_EXTERNAL_STORAGE,
                ) == PackageManager.PERMISSION_GRANTED
            }

        /** Whether this is a MediaStore file URI rather than a video URI. */
        fun isFileUri(uri: Uri): Boolean =
            uri.authority == MediaStore.AUTHORITY && uri.pathSegments.getOrNull(1) == "file"
    }
}
