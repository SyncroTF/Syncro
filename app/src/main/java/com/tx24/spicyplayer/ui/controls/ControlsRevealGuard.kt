package com.tx24.spicyplayer.ui.controls

import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset

/** Spicy's own player hides its controls on taps over the lyrics; Syncro's player handles that itself. */
@Suppress("UNUSED_PARAMETER")
fun Modifier.keepsControlsHidden(tapsOnly: Boolean = false, hit: (Offset) -> Boolean = { true }): Modifier = this
