package dev.anilbeesetti.nextplayer.feature.player.cast

import androidx.media3.common.C
import androidx.media3.common.Format
import androidx.media3.common.MimeTypes
import androidx.media3.common.util.UnstableApi
import androidx.media3.extractor.text.CuesWithTiming
import androidx.media3.extractor.text.SubtitleParser
import dev.anilbeesetti.nextplayer.core.common.extensions.normalizeSubtitleToUtf8
import dev.anilbeesetti.nextplayer.feature.player.service.ExternalSubtitleParsers
import java.nio.charset.Charset
import java.util.Locale

/** Cast accepts WebVTT, not SRT/ASS. Keep their text and timing, without local styling. */
@UnstableApi
internal fun castWebVtt(data: ByteArray, mimeType: String, charset: Charset? = null): ByteArray {
    if (mimeType == MimeTypes.TEXT_VTT) {
        return normalizeSubtitleToUtf8(
            data,
            0,
            data.size,
            preferredCharset = charset,
        ) ?: data
    }
    val parser = ExternalSubtitleParsers(charset).create(
        Format.Builder().setSampleMimeType(mimeType).build(),
    )
    val cues = mutableListOf<CuesWithTiming>()
    parser.parse(
        data,
        SubtitleParser.OutputOptions.allCues(),
    ) { cues.add(it) }
    return buildString {
        append("WEBVTT\n\n")
        for (timed in cues.sortedBy { it.startTimeUs }) {
            if (timed.startTimeUs == C.TIME_UNSET || timed.durationUs <= 0) continue
            val text = timed.cues.mapNotNull { it.text }.joinToString("\n").trim()
            if (text.isEmpty()) continue
            append(timestamp(timed.startTimeUs))
            append(" --> ")
            append(timestamp(timed.endTimeUs))
            append('\n')
            append(
                text.replace(
                    "&",
                    "&amp;",
                ).replace(
                    "<",
                    "&lt;",
                ).replace(
                    ">",
                    "&gt;",
                ),
            )
            append("\n\n")
        }
    }.toByteArray(Charsets.UTF_8)
}

private fun timestamp(timeUs: Long): String {
    val ms = (timeUs / 1000).coerceAtLeast(0)
    return String.format(
        Locale.ROOT,
        "%02d:%02d:%02d.%03d",
        ms / 3_600_000,
        ms / 60_000 % 60,
        ms / 1000 % 60,
        ms % 1000,
    )
}

private val VTT_TIMING = Regex(
    """^((?:\d+:)?\d{2}:\d{2}\.\d{3})(\s+-->\s+)((?:\d+:)?\d{2}:\d{2}\.\d{3})(.*)$""",
)

/**
 * Moves every cue [shiftMs] earlier, for a re-encoded stream that starts at that position. Cues
 * that end before the new start are dropped.
 */
internal fun shiftWebVtt(data: ByteArray, shiftMs: Long, speed: Double = 1.0): ByteArray {
    val text = data.toString(Charsets.UTF_8)
    val blocks = text.replace(
        "\r\n",
        "\n",
    ).split(Regex("\n{2,}"))
    val kept = blocks.mapNotNull { block ->
        val lines = block.split('\n')
        val timingIndex = lines.indexOfFirst { VTT_TIMING.matches(it) }
        if (timingIndex < 0) return@mapNotNull block
        val match = checkNotNull(VTT_TIMING.matchEntire(lines[timingIndex]))
        val (start, arrow, end, settings) = match.destructured
        // A sped-up stream reaches each cue sooner by the same factor.
        val endMs = ((parseVttTime(end) - shiftMs) / speed).toLong()
        if (endMs <= 0) return@mapNotNull null
        val startMs = ((parseVttTime(start) - shiftMs) / speed).toLong().coerceAtLeast(0)
        val timing = timestamp(startMs * 1000) + arrow + timestamp(endMs * 1000) + settings
        (lines.take(timingIndex) + timing + lines.drop(timingIndex + 1)).joinToString("\n")
    }
    return kept.joinToString("\n\n").toByteArray(Charsets.UTF_8)
}

private fun parseVttTime(value: String): Long {
    val parts = value.split(':')
    val seconds = parts.last().split('.')
    val hours = if (parts.size == 3) parts[0].toLong() else 0L
    val minutes = parts[parts.size - 2].toLong()
    return ((hours * 60 + minutes) * 60 + seconds[0].toLong()) * 1000 + seconds[1].toLong()
}
