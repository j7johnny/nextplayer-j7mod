package dev.anilbeesetti.nextplayer.feature.player.cast

import android.content.Context
import android.os.SystemClock
import android.util.Log
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.ProcessLifecycleOwner
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.common.util.Util
import androidx.media3.datasource.DataSource
import androidx.media3.exoplayer.ExoPlayer
import com.google.common.net.InetAddresses
import dev.anilbeesetti.cast.CastConnectionClosedException
import dev.anilbeesetti.cast.CastMedia
import dev.anilbeesetti.cast.CastPlaybackState
import dev.anilbeesetti.cast.CastReceiverFinishedException
import dev.anilbeesetti.cast.CastReceiverIdleException
import dev.anilbeesetti.cast.CastRecoveryTarget
import dev.anilbeesetti.cast.CastSession
import dev.anilbeesetti.nextplayer.core.ui.R as coreUiR
import dev.anilbeesetti.nextplayer.feature.player.extensions.getManuallySelectedTrackIndex
import dev.anilbeesetti.nextplayer.feature.player.extensions.seekToExactPosition
import dev.anilbeesetti.nextplayer.feature.player.service.PlaybackConnection
import dev.anilbeesetti.nextplayer.feature.player.service.PlaybackPresentation
import dev.anilbeesetti.nextplayer.feature.player.service.RequestHeadersDataSourceFactory
import dev.anilbeesetti.nextplayer.feature.player.service.containerMimeType
import dev.anilbeesetti.nextplayer.feature.player.service.isLegacyContainer
import dev.anilbeesetti.nextplayer.feature.player.service.toSubtitleCharset
import dev.anilbeesetti.nextplayer.feature.player.utils.apiHeaders
import java.io.EOFException
import java.net.SocketException
import java.net.SocketTimeoutException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

@UnstableApi
internal class PlaybackOutput(
    private val context: Context,
    private val dataSourceFactory: DataSource.Factory,
    private val localPlayer: ExoPlayer,
    private val subtitleTextEncoding: () -> String,
    private val onPlayerChanged: (Player) -> Unit,
    private val onPresentationChanged: (PlaybackPresentation) -> Unit,
) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private var active: Transfer? = null
    private var lastDevice: CastEndpoint? = null
    private var resumeAfterFailure = false
    private var recovery: Recovery? = null
    private val lifecycle = ProcessLifecycleOwner.get().lifecycle
    private val foregroundObserver = LifecycleEventObserver { _, event ->
        when (event) {
            Lifecycle.Event.ON_RESUME -> {
                active?.pausedRecovery?.onForeground(SystemClock.elapsedRealtime())
                reconnectIfPossible()
            }

            Lifecycle.Event.ON_PAUSE -> active?.let { transfer ->
                transfer.player?.let { player ->
                    transfer.canRecover = true
                    transfer.pausedRecovery.onBackground(paused = !player.playWhenReady)
                }
            }

            else -> Unit
        }
    }

    private var lost = false
    private val localListener = object : Player.Listener {
        override fun onEvents(player: Player, events: Player.Events) {
            val transfer = active
            if (transfer != null && transfer.player == null &&
                (player.playWhenReady || !transfer.matches(player))
            ) {
                endTransfer(
                    resume = false,
                    keepLocalIntent = true,
                )
                onPresentationChanged(PlaybackPresentation())
            } else if (lost && (player.playWhenReady || recovery?.matches(player) == false)) {
                lost = false
                recovery = null
                resumeAfterFailure = false
                onPresentationChanged(PlaybackPresentation())
            }
        }
    }

    init {
        localPlayer.addListener(localListener)
        lifecycle.addObserver(foregroundObserver)
    }

    fun connect(device: CastEndpoint): Boolean = try {
        connect(
            device,
            null,
        )
    } catch (error: Exception) {
        Log.w(
            "NextPlayerCast",
            "Cast connect failed",
            error,
        )
        reportFailure(error.message ?: error.javaClass.simpleName)
        false
    }

    // Says why casting stopped, so a failure on a real receiver can be reported and fixed.
    private fun reportFailure(reason: String) {
        android.os.Handler(android.os.Looper.getMainLooper()).post {
            android.widget.Toast.makeText(
                context,
                context.getString(
                    coreUiR.string.cast_failed_with_reason,
                    reason,
                ),
                android.widget.Toast.LENGTH_LONG,
            ).show()
        }
    }

    private fun connect(device: CastEndpoint, recovery: Recovery?): Boolean {
        val target = recovery?.target
        val choices = recovery?.trackChoices
        if (device == active?.device) return true
        val item = localPlayer.currentMediaItem ?: return false.also {
            reportFailure("no current video")
        }
        val configuration = item.localConfiguration ?: return false.also {
            reportFailure("no local configuration")
        }
        if (!item.canCastDirectly()) {
            reportFailure(
                "unsupported source ${configuration.uri.scheme} ${configuration.mimeType}",
            )
            return false
        }
        // Cast devices cannot decode RealMedia and the like, so the phone re-encodes those.
        val transcode = item.needsCastTranscode(context)
        val canTranscode = item.canCastTranscode()
        val speed = castSpeed(
            localPlayer.playbackParameters.speed,
            canTranscode,
            alwaysTranscode = transcode,
        )
        val mime = if (transcode) {
            "video/mp4"
        } else {
            item.containerMimeType(context)
                ?.takeUnless { it == "application/octet-stream" } ?: "video/mp4"
        }
        if (!item.canCastDirectly(mime)) {
            reportFailure("unsupported type $mime")
            return false
        }
        val wasPlaying = active?.let { it.player?.playWhenReady ?: it.wasPlaying }
            ?: (localPlayer.playWhenReady || resumeAfterFailure)
        endTransfer(resume = false)
        val address = InetAddresses.forString(device.host)
        val channel = CastSession(
            address,
            device.port,
        )
        val server = LocalCastServer(
            context = context,
            uri = configuration.uri,
            mimeType = mime,
            subtitleCharset = subtitleTextEncoding().toSubtitleCharset(),
            onTranscodeError = { reportFailure("transcoding: $it") },
            dataSourceFactory = RequestHeadersDataSourceFactory(
                dataSourceFactory,
                item.apiHeaders,
            ),
        )
        val transfer = Transfer(
            device,
            channel,
            item.mediaId,
            localPlayer.currentMediaItemIndex,
            wasPlaying,
            automaticRecovery = target != null,
        )
        this.recovery = null
        resumeAfterFailure = false
        lost = false
        active = transfer
        lastDevice = device
        val position = localPlayer.currentPosition
        val subtitleIndex = localPlayer.getManuallySelectedTrackIndex(C.TRACK_TYPE_TEXT)
        val selectedSubtitle =
            configuration.subtitleConfigurations.takeUnless { subtitleIndex == -1 }
                ?.firstOrNull { subtitle ->
                    subtitle.id != null && localPlayer.currentTracks.groups.any { group ->
                        group.type == C.TRACK_TYPE_TEXT && group.isSelected &&
                            group.mediaTrackGroup.getFormat(0).id == subtitle.id
                    }
                } ?: configuration.subtitleConfigurations.takeIf { subtitleIndex == null }
                ?.firstOrNull { it.selectionFlags and C.SELECTION_FLAG_DEFAULT != 0 }
        localPlayer.pause()
        onPresentationChanged(
            PlaybackPresentation(
                PlaybackConnection.CONNECTING,
                device.name,
                mediaItem = item,
                position = position,
                receiverId = device.serviceName,
            ),
        )
        transfer.reader = scope.launch {
            try {
                val (media, audioTracks, status) = withContext(Dispatchers.IO) {
                    val localAddress = if (target ==
                        null
                    ) {
                        channel.open()
                    } else {
                        channel.openForRecovery(target)
                    }
                    val host = checkNotNull(localAddress.hostAddress).substringBefore('%').let {
                        if (':' in it) "[$it]" else it
                    }
                    ensureActive()
                    val url = server.startServing(host)
                    ensureActive()
                    val audioTracks = server.inspectAudioTracks()
                    val subtitles = configuration.subtitleConfigurations.mapIndexedNotNull {
                            index,
                            subtitle,
                        ->
                        server.addSubtitle(
                            url,
                            SIDECAR_ID_BASE + index,
                            subtitle,
                        )
                    }
                    val media = CastMedia(
                        url = url,
                        mimeType = mime,
                        title = item.mediaMetadata.title?.toString(),
                        subtitles = subtitles,
                        activeSubtitleIds = subtitles.map { it.id }.filter {
                            val index = (it - SIDECAR_ID_BASE).toInt()
                            choices?.subtitleIds?.contains(it)
                                ?: (configuration.subtitleConfigurations[index] == selectedSubtitle)
                        }.toSet(),
                    )
                    ensureActive()
                    val selectedAudio = audioTracks.firstOrNull {
                        it.number == choices?.audioNumber
                    }
                    val loadedMedia = if (speed.transcoded) {
                        media.transcodedFrom(
                            position,
                            speed.factor,
                        )
                    } else if (selectedAudio == null) {
                        media
                    } else {
                        media.copy(
                            url = server.audioUrl(
                                url,
                                selectedAudio.number,
                            ),
                        )
                    }.copy(playbackRate = speed.rate)
                    val status = channel.load(
                        loadedMedia,
                        positionMs = if (speed.transcoded) 0 else position,
                        autoplay = transfer.wasPlaying,
                    )
                    Triple(
                        media,
                        audioTracks,
                        status,
                    )
                }
                if (active !== transfer) return@launch
                if (!transfer.matches(localPlayer) || localPlayer.playWhenReady) {
                    endTransfer(
                        resume = false,
                        keepLocalIntent = true,
                    )
                    onPresentationChanged(PlaybackPresentation())
                    return@launch
                }
                localPlayer.pause()
                val remote = DirectCastPlayer(
                    item,
                    localPlayer.duration,
                    position,
                    channel,
                    scope,
                    startPlaying = transfer.wasPlaying,
                    castMedia = media,
                    localAudioTracks = audioTracks,
                    initialChoices = choices,
                    audioUrl = {
                        server.audioUrl(
                            media.url,
                            it,
                        )
                    },
                    transcodedFrom = if (canTranscode) media::transcodedFrom else null,
                    alwaysTranscode = transcode,
                    initialSpeed = speed,
                ) {
                    if (active === transfer) {
                        fail(
                            transfer,
                            it,
                        )
                    }
                }
                remote.update(status)
                if (active !== transfer) {
                    remote.release()
                    return@launch
                }
                server.setPlaybackActive(transfer.wasPlaying)
                transfer.player = remote
                onPlayerChanged(remote)
                onPresentationChanged(
                    PlaybackPresentation(
                        PlaybackConnection.CAST,
                        device.name,
                        receiverId = device.serviceName,
                    ),
                )
                while (active === transfer) {
                    val next = withContext(Dispatchers.IO) { channel.readStatus() }
                    if (active === transfer) {
                        server.setPlaybackActive(
                            next.state in setOf(
                                CastPlaybackState.PLAYING,
                                CastPlaybackState.BUFFERING,
                                CastPlaybackState.LOADING,
                            ),
                        )
                        remote.update(next)
                        transfer.pausedRecovery.onStatus(
                            paused = !remote.playWhenReady,
                            foreground = lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED),
                        )
                    }
                }
            } catch (error: Exception) {
                if (error is CancellationException) throw error
                if (active === transfer) {
                    if (error is CastReceiverFinishedException) {
                        stop()
                    } else {
                        fail(
                            transfer,
                            error,
                        )
                    }
                }
            } finally {
                withContext(NonCancellable + Dispatchers.IO) {
                    transfer.closed.await()
                    server.stop()
                }
            }
        }
        return true
    }

    fun stop() {
        lost = false
        recovery = null
        resumeAfterFailure = false
        endTransfer(resume = false)
        onPresentationChanged(PlaybackPresentation())
    }

    fun playOnPhone() {
        lost = false
        recovery = null
        endTransfer(resume = true)
        if (resumeAfterFailure) localPlayer.play()
        resumeAfterFailure = false
        onPresentationChanged(PlaybackPresentation())
    }

    fun retry() {
        lastDevice?.let(::connect)
    }

    fun release() {
        lifecycle.removeObserver(foregroundObserver)
        recovery = null
        localPlayer.removeListener(localListener)
        endTransfer(resume = false)
        scope.cancel()
    }

    private fun fail(transfer: Transfer, error: Exception) {
        Log.w(
            "NextPlayerCast",
            "Direct Cast session failed",
            error,
        )
        reportFailure(error.message ?: error.javaClass.simpleName)
        val remote = transfer.player
        val idleWhilePaused = error is CastReceiverIdleException &&
            remote?.playWhenReady == false &&
            transfer.pausedRecovery.isEligible(SystemClock.elapsedRealtime())
        val target = if (remote != null && transfer.canRecover &&
            (error.canRecoverCast() || idleWhilePaused)
        ) {
            transfer.channel.recoveryTarget()
        } else {
            null
        }
        resumeAfterFailure = remote?.playWhenReady ?: transfer.wasPlaying
        endTransfer(
            resume = false,
            leaveReceiverRunning =
                target != null || transfer.automaticRecovery,
        )
        recovery = target?.let {
            Recovery(
                transfer.device,
                transfer.mediaId,
                transfer.mediaIndex,
                it,
                remote?.trackChoices(),
            )
        }
        lost = true
        if (reconnectIfPossible()) return
        onPresentationChanged(
            PlaybackPresentation(
                PlaybackConnection.LOST,
                transfer.device.name,
                receiverId = transfer.device.serviceName,
            ),
        )
    }

    private fun reconnectIfPossible(): Boolean {
        if (!lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED)) return false
        val pending = recovery ?: return false
        recovery = null
        return pending.matches(localPlayer) && connect(
            pending.device,
            pending,
        )
    }

    private fun endTransfer(
        resume: Boolean,
        keepLocalIntent: Boolean = false,
        leaveReceiverRunning: Boolean = false,
    ) {
        val transfer = active ?: return
        active = null
        transfer.reader?.cancel()
        val remote = transfer.player
        val shouldPlay = remote?.playWhenReady ?: transfer.wasPlaying
        if (remote != null) {
            if (transfer.matches(
                    localPlayer,
                )
            ) {
                localPlayer.seekToExactPosition(remote.currentPosition)
            }
            localPlayer.setPlaybackSpeed(remote.playbackParameters.speed)
            onPlayerChanged(localPlayer)
            remote.release()
        }
        if (!keepLocalIntent) localPlayer.playWhenReady = resume && shouldPlay
        // Close even if the service scope is released immediately afterwards.
        scope.launch(Dispatchers.IO + NonCancellable) {
            try {
                runCatching {
                    if (leaveReceiverRunning) {
                        transfer.channel.close()
                    } else {
                        transfer.channel.disconnect()
                    }
                }
            } finally {
                transfer.closed.complete(Unit)
            }
        }
    }

    private class Transfer(
        val device: CastEndpoint,
        val channel: CastSession,
        val mediaId: String,
        val mediaIndex: Int,
        val wasPlaying: Boolean,
        val automaticRecovery: Boolean,
        var reader: Job? = null,
        var player: DirectCastPlayer? = null,
    ) {
        var canRecover = !automaticRecovery
        val pausedRecovery = PausedCastRecovery()
        val closed = CompletableDeferred<Unit>()

        fun matches(player: Player): Boolean = player.currentMediaItemIndex == mediaIndex &&
            player.currentMediaItem?.mediaId == mediaId
    }

    private data class Recovery(
        val device: CastEndpoint,
        val mediaId: String,
        val mediaIndex: Int,
        val target: CastRecoveryTarget,
        val trackChoices: CastTrackChoices?,
    ) {
        fun matches(player: Player): Boolean = player.currentMediaItemIndex == mediaIndex &&
            player.currentMediaItem?.mediaId == mediaId
    }
}

private fun Exception.canRecoverCast(): Boolean =
    this is SocketException || this is SocketTimeoutException || this is EOFException ||
        this is CastConnectionClosedException

/** Whether the phone can re-encode this item while casting it: only local files. */
internal fun MediaItem.canCastTranscode(): Boolean = localConfiguration?.uri?.scheme in setOf(
    "file",
    "content",
)

/** Whether the phone has to re-encode this item for a Cast device to play it. */
internal fun MediaItem.needsCastTranscode(context: Context): Boolean =
    canCastTranscode() && isLegacyContainer(context)

/**
 * How casting plays at [speed]: the receiver plays up to twice as fast, and beyond that the phone
 * re-encodes a stream sped up by [factor] that the receiver plays at [rate].
 */
internal data class CastSpeed(
    val speed: Float,
    val factor: Double,
    val rate: Double,
    val transcoded: Boolean,
)

internal fun castSpeed(
    requested: Float,
    canTranscode: Boolean,
    alwaysTranscode: Boolean,
): CastSpeed {
    val max = if (canTranscode) MAX_CAST_SPEED else MAX_RECEIVER_RATE
    val speed = requested.takeIf { it.isFinite() }
        ?.coerceIn(
            MIN_RECEIVER_RATE.toFloat(),
            max.toFloat(),
        ) ?: 1f
    val factor = if (speed > MAX_RECEIVER_RATE) speed / MAX_RECEIVER_RATE else 1.0
    return CastSpeed(
        speed,
        factor,
        speed / factor,
        transcoded = alwaysTranscode || factor > 1,
    )
}

/**
 * The stream re-encoded from [positionMs] and sped up by [factor], with subtitles moved to its
 * zero-based, shorter timeline.
 */
internal fun CastMedia.transcodedFrom(positionMs: Long, factor: Double = 1.0): CastMedia = copy(
    url = "$url/${LocalCastServer.TRANSCODED}?start=$positionMs&speed=$factor",
    mimeType = "video/mp4",
    subtitles = subtitles.map { it.copy(url = "${it.url}?shift=$positionMs&speed=$factor") },
)

private const val MIN_RECEIVER_RATE = 0.5
private const val MAX_RECEIVER_RATE = 2.0

// Faster than this, the phone cannot decode most videos quickly enough to keep up.
private const val MAX_CAST_SPEED = 4.0

@UnstableApi
internal fun MediaItem.canCastDirectly(mimeType: String? = localConfiguration?.mimeType): Boolean {
    val config = localConfiguration ?: return false
    if (config.drmConfiguration != null || config.uri.scheme in setOf(
            "rtsp",
            "rtmp",
            "udp",
        )
    ) {
        return false
    }
    if (mimeType?.substringBefore(';')?.trim()?.lowercase() in manifestMimeTypes) return false
    return Util.inferContentTypeForUriAndMimeType(
        config.uri,
        mimeType,
    ) == C.CONTENT_TYPE_OTHER
}

private const val SIDECAR_ID_BASE = 1_000_000L

private val manifestMimeTypes = setOf(
    "application/vnd.apple.mpegurl",
    "application/x-mpegurl",
    "audio/mpegurl",
    "audio/x-mpegurl",
    "application/dash+xml",
)
