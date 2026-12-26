package com.kuromusic

import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.kuromusic.data.lyrics.LyricAlignment
import com.kuromusic.data.lyrics.LyricLine
import com.kuromusic.data.settings.AppSettings
import com.kuromusic.ui.player.ExternalLyricsRenderer
import com.kuromusic.ui.player.ExternalLyricsRequest
import com.kuromusic.data.settings.PerformanceMode
import com.tx24.spicyplayer.lyrics.spicy.RenderConfig
import com.tx24.spicyplayer.lyrics.spicy.ScrollConfig
import com.tx24.spicyplayer.lyrics.spicy.canvas.LyricsView
import com.tx24.spicyplayer.lyrics.spicy.models.Line
import com.tx24.spicyplayer.lyrics.spicy.models.LineRole
import com.tx24.spicyplayer.lyrics.spicy.models.LyricsType
import com.tx24.spicyplayer.lyrics.spicy.models.Word
import com.tx24.spicyplayer.lyrics.spicy.models.buildDisplayTimeline

/**
 * Draws the lyrics in Spicy Lyrics' style, through its own renderer, when the Settings switch is on.
 * The lines come from whichever source answered (Spicy, Apple hosts, LRCLIB...); only the drawing is Spicy's.
 */
@Composable
fun rememberSpicyLyricsRenderer(): ExternalLyricsRenderer? {
    val enabled by AppSettings.spicyLyricsStyle.collectAsStateWithLifecycle()
    val renderer = remember { ExternalLyricsRenderer(enabled = { true }) { request -> SpicyLyricsHost(request) } }
    // Off: no renderer at all, so the panel draws the lyrics the way Syncro does.
    return if (enabled) renderer else null
}

@Composable
private fun SpicyLyricsHost(request: ExternalLyricsRequest) {
    val adapted = remember(request.lines) { SpicyLyricsAdapter.adapt(request.lines) }
    val timeline = remember(adapted) {
        buildDisplayTimeline(adapted.lines, minimalMode = false, holdThroughShortGaps = false)
    }
    // Spicy's Early Scroll (at its own default of 250 ms) and Smooth Scrolling, on unless turned off.
    val smoothScroll by AppSettings.lyricsSmoothScroll.collectAsStateWithLifecycle()
    val lyricsBlur by AppSettings.lyricsBlur.collectAsStateWithLifecycle()
    val mode by AppSettings.performanceMode.collectAsStateWithLifecycle()
    val config = remember(smoothScroll, lyricsBlur, mode) {
        RenderConfig.FULL.copy(
            // Glow and distance blur are the two costly passes on a small phone.
            glowEnabled = mode == PerformanceMode.QUALITY ||
                (mode == PerformanceMode.BALANCED && !AppSettings.lowEndDevice),
            distanceBlurEnabled = lyricsBlur,
            scroll = if (smoothScroll) ScrollConfig(leadMs = 250L, smooth = true) else ScrollConfig(),
        )
    }
    LyricsView(
        lines = timeline,
        documentId = remember(request.lines) { request.lines.hashCode().toString() },
        currentTimeMs = request.positionMs,
        onSeekWord = request.onSeekToLine,
        isPlaying = request.isPlaying,
        lyricsType = adapted.type,
        config = config,
        focusAnchorFraction = 0.5f,
        restTopFraction = 0.25f,
        modifier = request.modifier,
        onTapLowerLines = if (request.revealControlsOnTap) request.onRevealControls else null,
    )
}

/** Syncro's lyric lines as Spicy's renderer wants them. */
internal object SpicyLyricsAdapter {
    class Adapted(val lines: List<Line>, val type: LyricsType)

    fun adapt(source: List<LyricLine>): Adapted {
        val synced = source.any { it.timeMs > 0L }
        val wordTimed = source.any { it.words.isNotEmpty() || it.background?.words?.isNotEmpty() == true }
        val type = when {
            wordTimed -> LyricsType.Syllable
            synced -> LyricsType.Line
            else -> LyricsType.Static
        }
        val out = ArrayList<Line>(source.size)
        var group = 0
        source.forEachIndexed { index, line ->
            if (line.isGap) return@forEachIndexed
            val nextStart = source.drop(index + 1).firstOrNull { it.timeMs > line.timeMs }?.timeMs
            val end = line.sungUntilMs ?: line.words.lastOrNull()?.endMs ?: nextStart ?: (line.timeMs + 4_000L)
            val opposite = line.alignment == LyricAlignment.End
            val id = group++
            out += toLine(line, type, line.timeMs, end, opposite, id, LineRole.LEAD)
            line.background?.takeIf { it.text.isNotBlank() }?.let { bg ->
                val bgEnd = bg.sungUntilMs ?: bg.words.lastOrNull()?.endMs ?: end
                out += toLine(bg, type, bg.timeMs.takeIf { it > 0 } ?: line.timeMs, bgEnd, opposite, id, LineRole.BACKGROUND)
            }
        }
        return Adapted(out, type)
    }

    private fun toLine(line: LyricLine, type: LyricsType, start: Long, end: Long, opposite: Boolean, group: Int, role: LineRole): Line {
        val words = if (type == LyricsType.Syllable && line.words.isNotEmpty()) wordsOf(line) else
            listOf(Word(line.text, start, end.coerceAtLeast(start + 1)))
        return Line(
            words = words,
            startMs = start,
            endMs = end.coerceAtLeast(start + 1),
            role = role,
            groupId = group,
            oppositeAligned = opposite,
            lineTimed = type == LyricsType.Syllable && line.words.isEmpty(),
        )
    }

    /** One Spicy word per Syncro syllable (or per word), flagged as joined where no space separates them. */
    private fun wordsOf(line: LyricLine): List<Word> {
        val out = ArrayList<Word>()
        line.words.forEachIndexed { i, word ->
            val span = line.wordSpans.getOrNull(i)
            val attachedToPrevious = i > 0 && span != null &&
                line.wordSpans.getOrNull(i - 1)?.let { it.last + 1 == span.first } == true
            if (word.syllables.isEmpty()) {
                out += Word(word.text, word.startMs, word.endMs.coerceAtLeast(word.startMs + 1), isPartOfWord = attachedToPrevious)
            } else {
                word.syllables.forEachIndexed { j, s ->
                    val text = word.text.substring(s.startChar.coerceIn(0, word.text.length), s.endChar.coerceIn(0, word.text.length))
                    if (text.isEmpty()) return@forEachIndexed
                    out += Word(text, s.startMs, s.endMs.coerceAtLeast(s.startMs + 1), isPartOfWord = j > 0 || attachedToPrevious)
                }
            }
        }
        return out
    }
}
