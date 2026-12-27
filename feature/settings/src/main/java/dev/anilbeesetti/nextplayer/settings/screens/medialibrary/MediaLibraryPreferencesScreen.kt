package dev.anilbeesetti.nextplayer.settings.screens.medialibrary

import android.content.ActivityNotFoundException
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.provider.DocumentsContract
import android.provider.Settings
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.FilledTonalIconButton
import androidx.compose.material3.Icon
import androidx.compose.material3.ListItemDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.tooling.preview.PreviewLightDark
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.anilbeesetti.nextplayer.core.media.services.EXTERNAL_STORAGE_DOCUMENTS_AUTHORITY
import dev.anilbeesetti.nextplayer.core.media.services.UnindexedVideoSource
import dev.anilbeesetti.nextplayer.core.media.services.externalStorageDocumentPath
import dev.anilbeesetti.nextplayer.core.model.ThumbnailGenerationStrategy
import dev.anilbeesetti.nextplayer.core.ui.R
import dev.anilbeesetti.nextplayer.core.ui.components.CancelButton
import dev.anilbeesetti.nextplayer.core.ui.components.ClickablePreferenceItem
import dev.anilbeesetti.nextplayer.core.ui.components.ListSectionTitle
import dev.anilbeesetti.nextplayer.core.ui.components.NextDialog
import dev.anilbeesetti.nextplayer.core.ui.components.NextTopAppBar
import dev.anilbeesetti.nextplayer.core.ui.components.PreferenceSlider
import dev.anilbeesetti.nextplayer.core.ui.components.PreferenceSwitch
import dev.anilbeesetti.nextplayer.core.ui.components.WatchHistoryConfirmationDialog
import dev.anilbeesetti.nextplayer.core.ui.components.playbackScreenInsets
import dev.anilbeesetti.nextplayer.core.ui.components.rememberRestorableFocusState
import dev.anilbeesetti.nextplayer.core.ui.components.restorableFocusGroup
import dev.anilbeesetti.nextplayer.core.ui.components.restorableFocusItem
import dev.anilbeesetti.nextplayer.core.ui.components.tvFocusDown
import dev.anilbeesetti.nextplayer.core.ui.designsystem.NextIcons
import dev.anilbeesetti.nextplayer.core.ui.theme.NextPlayerTheme
import kotlin.math.roundToInt

@Composable
fun MediaLibraryPreferencesScreen(viewModel: MediaLibraryPreferencesViewModel) {
    val state by viewModel.state.collectAsStateWithLifecycle()

    MediaLibraryPreferencesScreenContent(
        state = state,
        onAction = viewModel::onAction,
    )
}

@OptIn(
    ExperimentalMaterial3Api::class,
    ExperimentalMaterial3ExpressiveApi::class,
)
@Composable
private fun MediaLibraryPreferencesScreenContent(
    state: MediaLibraryPreferencesUiState,
    onAction: (MediaLibraryPreferencesUiEvent) -> Unit,
) {
    val preferences = state.preferences
    var enableHistoryConfirmation by rememberSaveable { mutableStateOf<Boolean?>(value = null) }
    var folderToRemove by rememberSaveable { mutableStateOf<String?>(value = null) }
    val context = LocalContext.current
    val pickDirectScanFolder = rememberLauncherForActivityResult(
        ActivityResultContracts.OpenDocumentTree(),
    ) { treeUri ->
        if (treeUri == null) return@rememberLauncherForActivityResult
        if (treeUri.authority != EXTERNAL_STORAGE_DOCUMENTS_AUTHORITY) {
            Toast.makeText(
                context,
                R.string.direct_scan_folder_unsupported,
                Toast.LENGTH_LONG,
            ).show()
            return@rememberLauncherForActivityResult
        }
        // Keep access after restarts; the folder's .nomedia file is left untouched.
        // Write access lets the player delete subtitle files here; read alone still plays.
        try {
            context.contentResolver.takePersistableUriPermission(
                treeUri,
                Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION,
            )
        } catch (_: SecurityException) {
            context.contentResolver.takePersistableUriPermission(
                treeUri,
                Intent.FLAG_GRANT_READ_URI_PERMISSION,
            )
        }
        onAction(MediaLibraryPreferencesUiEvent.AddDirectScanFolder(treeUri.toString()))
    }

    var allFilesAccess by remember {
        mutableStateOf(UnindexedVideoSource.hasAllFilesAccess(context))
    }
    val openAllFilesAccess = rememberLauncherForActivityResult(
        ActivityResultContracts.StartActivityForResult(),
    ) { allFilesAccess = UnindexedVideoSource.hasAllFilesAccess(context) }

    val focusState = rememberRestorableFocusState()

    Scaffold(
        contentWindowInsets = playbackScreenInsets(),
        topBar = {
            NextTopAppBar(
                title = stringResource(id = R.string.media_library),
                navigationIcon = {
                    FilledTonalIconButton(
                        onClick = {
                            onAction(MediaLibraryPreferencesUiEvent.NavigateUp)
                        },
                        modifier = Modifier.tvFocusDown(focusState.requester),
                    ) {
                        Icon(
                            imageVector = NextIcons.ArrowBack,
                            contentDescription = stringResource(id = R.string.navigate_up),
                        )
                    }
                },
            )
        },
        containerColor = MaterialTheme.colorScheme.surfaceContainer,
    ) { innerPadding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .verticalScroll(state = rememberScrollState())
                .restorableFocusGroup(state = focusState)
                .padding(paddingValues = innerPadding)
                .padding(horizontal = 16.dp),
        ) {
            ListSectionTitle(text = stringResource(id = R.string.media_library))
            Column(
                verticalArrangement = Arrangement.spacedBy(ListItemDefaults.SegmentedGap),
            ) {
                PreferenceSwitch(
                    modifier = Modifier.restorableFocusItem(
                        state = focusState,
                        key = "mark_last_played",
                    ),
                    title = stringResource(id = R.string.mark_last_played_media),
                    description = stringResource(
                        id = R.string.mark_last_played_media_desc,
                    ),
                    icon = NextIcons.Check,
                    isChecked = preferences.markLastPlayedMedia,
                    onClick = {
                        onAction(MediaLibraryPreferencesUiEvent.ToggleMarkLastPlayedMedia)
                    },
                    isFirstItem = true,
                    isLastItem = false,
                )
                PreferenceSlider(
                    modifier = Modifier.restorableFocusItem(
                        state = focusState,
                        key = "mark_new_media",
                    ),
                    title = stringResource(id = R.string.mark_new_media),
                    description = if (preferences.newVideoThresholdDays == 0) {
                        stringResource(id = R.string.off)
                    } else {
                        pluralStringResource(
                            id = R.plurals.days_count,
                            preferences.newVideoThresholdDays,
                            preferences.newVideoThresholdDays,
                        )
                    },
                    icon = NextIcons.Update,
                    value = preferences.newVideoThresholdDays.toFloat(),
                    valueRange = 0f..30f,
                    steps = 29,
                    onValueChange = {
                        onAction(
                            MediaLibraryPreferencesUiEvent.UpdateNewVideoThreshold(it.roundToInt()),
                        )
                    },
                    isLastItem = true,
                )
            }

            ListSectionTitle(text = stringResource(id = R.string.scan))
            Column(
                verticalArrangement = Arrangement.spacedBy(ListItemDefaults.SegmentedGap),
            ) {
                ClickablePreferenceItem(
                    modifier = Modifier.restorableFocusItem(
                        state = focusState,
                        key = "manage_folders",
                    ),
                    title = stringResource(id = R.string.manage_folders),
                    description = stringResource(id = R.string.manage_folders_desc),
                    icon = NextIcons.FolderOff,
                    onClick = { onAction(MediaLibraryPreferencesUiEvent.OpenFolders) },
                    isFirstItem = true,
                    isLastItem = true,
                )
            }

            ListSectionTitle(text = stringResource(id = R.string.direct_scan_folders))
            Column(
                verticalArrangement = Arrangement.spacedBy(ListItemDefaults.SegmentedGap),
            ) {
                preferences.directScanFolders.forEachIndexed { index, treeUri ->
                    val path = directScanFolderPath(treeUri)
                    ClickablePreferenceItem(
                        modifier = Modifier.restorableFocusItem(
                            state = focusState,
                            key = "direct_scan_folder_$treeUri",
                        ),
                        title = path?.substringAfterLast('/') ?: treeUri,
                        description = path,
                        icon = NextIcons.Folder,
                        onClick = { folderToRemove = treeUri },
                        isFirstItem = index == 0,
                    )
                }
                ClickablePreferenceItem(
                    modifier = Modifier.restorableFocusItem(
                        state = focusState,
                        key = "add_direct_scan_folder",
                    ),
                    title = stringResource(id = R.string.add_direct_scan_folder),
                    description = stringResource(id = R.string.direct_scan_folders_desc),
                    icon = NextIcons.Add,
                    onClick = { pickDirectScanFolder.launch(null) },
                    isFirstItem = preferences.directScanFolders.isEmpty(),
                    isLastItem = true,
                )
            }

            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                PreferenceSwitch(
                    modifier = Modifier.restorableFocusItem(
                        state = focusState,
                        key = "unindexed_videos",
                    ),
                    title = stringResource(id = R.string.show_unindexed_videos),
                    description = stringResource(id = R.string.show_unindexed_videos_desc),
                    icon = NextIcons.Video,
                    isChecked = allFilesAccess,
                    onClick = {
                        val appPage = Intent(
                            Settings.ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION,
                            Uri.fromParts(
                                "package",
                                context.packageName,
                                null,
                            ),
                        )
                        val fallback = Intent(Settings.ACTION_MANAGE_ALL_FILES_ACCESS_PERMISSION)
                        try {
                            openAllFilesAccess.launch(appPage)
                        } catch (_: ActivityNotFoundException) {
                            openAllFilesAccess.launch(fallback)
                        }
                    },
                    isFirstItem = true,
                    isLastItem = true,
                )
            }

            ListSectionTitle(text = stringResource(id = R.string.history))
            Column(
                verticalArrangement = Arrangement.spacedBy(ListItemDefaults.SegmentedGap),
            ) {
                PreferenceSwitch(
                    modifier = Modifier.restorableFocusItem(
                        state = focusState,
                        key = "watch_history",
                    ),
                    title = stringResource(id = R.string.watch_history),
                    description = stringResource(id = R.string.watch_history_desc),
                    icon = NextIcons.History,
                    isChecked = !preferences.isHistoryPaused,
                    onClick = { enableHistoryConfirmation = preferences.isHistoryPaused },
                    isFirstItem = true,
                )
                PreferenceSwitch(
                    modifier = Modifier.restorableFocusItem(
                        state = focusState,
                        key = "network_watch_history",
                    ),
                    title = stringResource(id = R.string.network_watch_history),
                    description = stringResource(id = R.string.network_watch_history_desc),
                    icon = NextIcons.Network,
                    enabled = !preferences.isHistoryPaused,
                    isChecked = preferences.includeNetworkWatchHistory,
                    onClick = {
                        onAction(MediaLibraryPreferencesUiEvent.ToggleIncludeNetworkWatchHistory)
                    },
                    isLastItem = true,
                )
            }

            ListSectionTitle(text = stringResource(id = R.string.thumbnail))
            Column(
                verticalArrangement = Arrangement.spacedBy(ListItemDefaults.SegmentedGap),
            ) {
                ClickablePreferenceItem(
                    modifier = Modifier.restorableFocusItem(
                        state = focusState,
                        key = "thumbnail",
                    ),
                    title = stringResource(id = R.string.thumbnail_generation),
                    description = when (preferences.thumbnailGenerationStrategy) {
                        ThumbnailGenerationStrategy.FIRST_FRAME -> stringResource(
                            id = R.string.first_frame,
                        )

                        ThumbnailGenerationStrategy.FRAME_AT_PERCENTAGE -> stringResource(
                            R.string.frame_at_position,
                        )

                        ThumbnailGenerationStrategy.HYBRID -> stringResource(id = R.string.hybrid)
                    },
                    icon = NextIcons.Image,
                    onClick = { onAction(MediaLibraryPreferencesUiEvent.OpenThumbnails) },
                    isFirstItem = true,
                    isLastItem = true,
                )
            }
        }
    }

    folderToRemove?.let { treeUri ->
        NextDialog(
            onDismissRequest = { folderToRemove = null },
            title = { Text(text = stringResource(id = R.string.remove_direct_scan_folder)) },
            content = { Text(text = directScanFolderPath(treeUri) ?: treeUri) },
            confirmButton = {
                TextButton(
                    onClick = {
                        runCatching {
                            context.contentResolver.releasePersistableUriPermission(
                                Uri.parse(treeUri),
                                Intent.FLAG_GRANT_READ_URI_PERMISSION,
                            )
                        }
                        onAction(MediaLibraryPreferencesUiEvent.RemoveDirectScanFolder(treeUri))
                        folderToRemove = null
                    },
                ) { Text(text = stringResource(id = R.string.remove)) }
            },
            dismissButton = { CancelButton(onClick = { folderToRemove = null }) },
        )
    }

    enableHistoryConfirmation?.let { enableHistory ->
        WatchHistoryConfirmationDialog(
            enableHistory = enableHistory,
            onConfirm = {
                onAction(
                    MediaLibraryPreferencesUiEvent.SetWatchHistoryEnabled(enabled = enableHistory),
                )
                enableHistoryConfirmation = null
            },
            onDismiss = { enableHistoryConfirmation = null },
        )
    }
}

private fun directScanFolderPath(treeUri: String): String? = runCatching {
    externalStorageDocumentPath(DocumentsContract.getTreeDocumentId(Uri.parse(treeUri)))
}.getOrNull()

@PreviewLightDark
@Composable
private fun MediaLibraryPreferencesScreenPreview() {
    NextPlayerTheme {
        MediaLibraryPreferencesScreenContent(
            state = MediaLibraryPreferencesUiState(),
            onAction = {},
        )
    }
}
