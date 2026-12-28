package dev.anilbeesetti.nextplayer.feature.player.service

import android.content.Context
import android.net.Uri
import android.provider.OpenableColumns
import android.webkit.MimeTypeMap
import androidx.media3.common.C
import androidx.media3.common.Format
import androidx.media3.common.MediaItem
import androidx.media3.common.ParserException
import androidx.media3.common.util.UnstableApi
import androidx.media3.common.util.Util
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.DataSpec
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import androidx.media3.exoplayer.source.MediaSource
import androidx.media3.exoplayer.source.UnrecognizedInputFormatException
import androidx.media3.extractor.text.DefaultSubtitleParserFactory
import androidx.media3.extractor.text.SubtitleParser
import dev.anilbeesetti.nextplayer.feature.player.dolbyvision.DolbyVisionExtractorsFactory
import dev.anilbeesetti.nextplayer.feature.player.extensions.copy
import dev.anilbeesetti.nextplayer.feature.player.extensions.externalAudio
import dev.anilbeesetti.nextplayer.feature.player.extensions.ffmpegExtraction
import dev.anilbeesetti.nextplayer.feature.player.extensions.videoDecoderMode
import dev.anilbeesetti.nextplayer.feature.player.model.DecoderMode
import dev.anilbeesetti.nextplayer.feature.player.utils.apiHeaders
import io.github.anilbeesetti.nextlib.media3ext.ffdecoder.FfmpegMediaSourceFactory
import io.github.anilbeesetti.nextlib.media3ext.ffdecoder.FfmpegSubtitleExtractorsFactory
import io.github.anilbeesetti.nextlib.media3ext.ffdecoder.SubtitleRenderingMode
import io.github.anilbeesetti.nextlib.media3ext.ffdecoder.withFfmpegSubtitles
import io.github.anilbeesetti.nextlib.media3ext.ffdecoder.withSeekableSubtitles

/** Creates independent sources so headers follow an item, including manifests, segments and subtitles. */
@UnstableApi
internal class ApiMediaSourceFactory(
    private val context: Context,
    private val dataSourceFactory: DataSource.Factory,
    private val applyEmbeddedStyles: () -> Boolean,
    private val subtitleTextEncoding: () -> String,
    private val convertDolbyVision: () -> Boolean,
    private val probeDolbyVision: () -> Boolean,
    private val onNativeHdr10PlusDetected: () -> Unit,
) : MediaSource.Factory by DefaultMediaSourceFactory(
    context,
).setDataSourceFactory(dataSourceFactory) {
    override fun createMediaSource(mediaItem: MediaItem): MediaSource {
        val sources = RequestHeadersDataSourceFactory(
            dataSourceFactory,
            mediaItem.apiHeaders,
        )
        val preferredCharset = subtitleTextEncoding().toSubtitleCharset()
        val sidecarParsers = ExternalSubtitleParsers(preferredCharset)
        val useEmbeddedStyles = applyEmbeddedStyles()
        if (mediaItem.usesFfmpegExtractor) {
            return FfmpegMediaSourceFactory(sources).createMediaSource(
                item = mediaItem,
                subtitleRenderingMode = if (useEmbeddedStyles) {
                    SubtitleRenderingMode.FFMPEG
                } else {
                    SubtitleRenderingMode.MEDIA3
                },
                sidecarSubtitleParserFactory = sidecarParsers,
                transformAssSidecar = sidecarParsers::normalizeAss,
            )
        }
        val sidecarTracks = mediaItem.localConfiguration?.subtitleConfigurations.orEmpty()
            .mapTo(mutableSetOf()) { it.mimeType to it.id }
        val defaultParsers = DefaultSubtitleParserFactory()
        val parsers = object : SubtitleParser.Factory by defaultParsers {
            override fun create(format: Format): SubtitleParser =
                if (format.containerMimeType == null &&
                    (format.sampleMimeType to format.id) in sidecarTracks
                ) {
                    sidecarParsers.create(format)
                } else {
                    defaultParsers.create(format)
                }
        }
        val extractors = FfmpegSubtitleExtractorsFactory()
        val factory = DefaultMediaSourceFactory(
            context,
            if (mediaItem.supportsDolbyVisionConversion) {
                DolbyVisionExtractorsFactory(
                    extractors,
                    convertDolbyVision,
                    probeDolbyVision,
                    onNativeHdr10PlusDetected,
                )
            } else {
                extractors
            },
        ).setDataSourceFactory(sources)
        val subtitleFactory = if (useEmbeddedStyles) {
            factory.withFfmpegSubtitles(
                sources,
                parsers,
                sidecarParsers::normalizeAss,
            )
        } else {
            factory.withSeekableSubtitles(sources).setSubtitleParserFactory(parsers)
        }
        return subtitleFactory.createMediaSource(mediaItem)
    }
}

private val Uri.isHttp: Boolean get() = scheme == "http" || scheme == "https"

@UnstableApi
internal class RequestHeadersDataSourceFactory(
    private val delegate: DataSource.Factory,
    private val headers: Map<String, String>,
) : DataSource.Factory {
    override fun createDataSource(): DataSource {
        val source = delegate.createDataSource()
        return object : DataSource by source {
            override fun open(dataSpec: DataSpec): Long = source.open(
                if (dataSpec.uri.isHttp) {
                    dataSpec.buildUpon().setHttpRequestHeaders(
                        headers + dataSpec.httpRequestHeaders,
                    ).build()
                } else {
                    dataSpec
                },
            )
        }
    }
}

@get:UnstableApi
internal val MediaItem.supportsDolbyVisionConversion: Boolean
    get() {
        val config = localConfiguration ?: return false
        return !usesFfmpegExtractor && mediaMetadata.videoDecoderMode != DecoderMode.FFMPEG &&
            config.drmConfiguration == null &&
            Util.inferContentType(
                config.uri,
                config.mimeType,
            ) == C.CONTENT_TYPE_OTHER
    }

@get:UnstableApi
internal val MediaItem.usesFfmpegExtractor: Boolean
    get() {
        val config = localConfiguration ?: return false
        return mediaMetadata.ffmpegExtraction && config.drmConfiguration == null &&
            Util.inferContentType(
                config.uri,
                config.mimeType,
            ) == C.CONTENT_TYPE_OTHER
    }

internal val MediaItem.videoDecoderBackend: DecoderMode
    get() = when {
        mediaMetadata.videoDecoderMode == DecoderMode.FFMPEG -> DecoderMode.FFMPEG
        usesFfmpegExtractor -> DecoderMode.HW_PLUS
        else -> DecoderMode.HARDWARE
    }

internal fun MediaItem.withVideoDecoder(
    mode: DecoderMode,
    useFfmpegForSoftware: Boolean,
    useFfmpegForAuto: Boolean = mediaMetadata.ffmpegExtraction,
): MediaItem = copy(
    videoDecoderMode = mode,
    ffmpegExtraction = when (mode) {
        DecoderMode.HW_PLUS -> true
        DecoderMode.FFMPEG -> useFfmpegForSoftware
        DecoderMode.HARDWARE -> false
        DecoderMode.AUTO -> useFfmpegForAuto
    },
)

internal fun MediaItem.hasPrimaryParserError(error: Throwable): Boolean {
    val config = localConfiguration ?: return false
    val parserError = generateSequence(error) {
        it.cause
    }.filterIsInstance<ParserException>().firstOrNull()
    return when (parserError) {
        null -> false
        is UnrecognizedInputFormatException -> parserError.uri == config.uri
        else -> mediaMetadata.externalAudio.isEmpty() && config.subtitleConfigurations.isEmpty()
    }
}

internal fun MediaItem.isMpegProgramStream(context: Context): Boolean =
    containerMimeType(context) in listOf(
        "video/mpeg",
        "video/mp2p",
    )

// Media3 cannot read these containers (RealMedia, ASF) or drops the older video and audio formats
// they usually hold (DivX 3, WMV, MJPEG in AVI; Sorenson and VP6 in FLV; Theora in Ogg).
private val legacyContainerMimeTypes = setOf(
    "application/vnd.rn-realmedia",
    "application/vnd.rn-realmedia-vbr",
    "video/vnd.rn-realvideo",
    "video/x-pn-realvideo",
    "video/avi",
    "video/x-msvideo",
    "video/x-ms-wmv",
    "video/x-ms-asf",
    "video/x-flv",
    "video/ogg",
)

private val legacyContainerExtensions = setOf(
    "rm",
    "rmvb",
    "avi",
    "divx",
    "wmv",
    "asf",
    "flv",
    "ogv",
)

internal fun MediaItem.isLegacyContainer(context: Context): Boolean {
    val uri = localConfiguration?.uri ?: return false
    val extension = uri.lastPathSegment?.fileExtension()
    if (extension in legacyContainerExtensions) return true
    if (containerMimeType(context) in legacyContainerMimeTypes) return true
    // MediaStore file URIs (content://media/external/file/42) carry no name, so ask for it.
    if (uri.scheme != "content") return false
    val name = runCatching {
        context.contentResolver.query(
            uri,
            arrayOf(OpenableColumns.DISPLAY_NAME),
            null,
            null,
            null,
        )?.use { cursor -> if (cursor.moveToFirst()) cursor.getString(0) else null }
    }.getOrNull()
    return name?.fileExtension() in legacyContainerExtensions
}

private fun String.fileExtension(): String = substringAfterLast(
    '.',
    missingDelimiterValue = "",
).lowercase()

/** Whether the automatic decoder mode should open this item with the FFmpeg reader first. */
internal fun MediaItem.prefersFfmpegReader(context: Context): Boolean =
    isMpegProgramStream(context) || isLegacyContainer(context)

// The standard readers preserve embedded TX3G and WebVTT in software mode.
internal fun MediaItem.requiresStandardReaderForSoftware(context: Context): Boolean =
    containerMimeType(context) in listOf(
        "video/mp4",
        "video/webm",
    )

internal fun MediaItem.containerMimeType(context: Context): String? {
    val config = localConfiguration ?: return null
    val extension = config.uri.lastPathSegment?.substringAfterLast('.')?.lowercase()
    return config.mimeType ?: if (config.uri.scheme == "content") {
        runCatching { context.contentResolver.getType(config.uri) }.getOrNull()
    } else if (extension == "vob") {
        "video/mpeg"
    } else {
        MimeTypeMap.getSingleton().getMimeTypeFromExtension(extension)
    }
}
