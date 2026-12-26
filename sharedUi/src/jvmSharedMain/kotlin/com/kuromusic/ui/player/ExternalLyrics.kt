package com.kuromusic.ui.player

import androidx.compose.runtime.Composable
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Modifier
import com.kuromusic.data.lyrics.LyricLine

/** What a replacement lyrics renderer is given: the lines, a per-frame clock and the way back to the player. */
class ExternalLyricsRequest(
    val lines: List<LyricLine>,
    val trackKey: String,
    /** Song position in ms, already smoothed per frame and with the user's offset applied. */
    val positionMs: () -> Long,
    val isPlaying: Boolean,
    val onSeekToLine: (Long) -> Unit,
    /** Brings the player's controls back; the renderer calls it when a line near the bottom is tapped. */
    val onRevealControls: () -> Unit,
    /** True while the controls are away, so a tap near the bottom has something to bring back. */
    val revealControlsOnTap: Boolean,
    val modifier: Modifier,
)

/**
 * Lets the host app draw the lyrics itself (Syncro draws them in Spicy's style). Null, or a renderer
 * that is not wanted right now, leaves the panel to draw them as before.
 */
class ExternalLyricsRenderer(
    /** Read inside composition: false falls back to the built-in panel. */
    val enabled: () -> Boolean,
    val content: @Composable (ExternalLyricsRequest) -> Unit,
)

val LocalExternalLyrics = staticCompositionLocalOf<ExternalLyricsRenderer?> { null }
