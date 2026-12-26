package com.kuromusic.playback

import androidx.media3.common.Player
import com.kuromusic.data.Http
import com.kuromusic.data.listentogether.ListenTogether
import com.kuromusic.data.settings.AppSettings
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import okhttp3.Request
import java.security.MessageDigest

/**
 * Skips the parts of a music video that are not music (spoken intros, outros),
 * as marked by SponsorBlock users. Data from https://sponsor.ajay.app
 *
 * Only the first four characters of a hash of the video id are sent.
 */
class SponsorBlockSkipper(private val player: () -> Player?) {

    private data class Segment(val startMs: Long, val endMs: Long)

    private var videoId: String? = null
    private var segments: List<Segment> = emptyList()
    private val skipped = mutableSetOf<Segment>()
    private var request: Job? = null

    /** Runs for as long as [scope], which must be on the main thread. */
    fun start(scope: CoroutineScope) = scope.launch {
        while (true) {
            delay(POLL_MS)
            tick(scope)
        }
    }

    private fun tick(scope: CoroutineScope) {
        if (!AppSettings.sponsorBlock.value || ListenTogether.state.value.inParty) return
        val current = player() ?: return
        if (!current.isPlaying) return
        val id = current.currentMediaItem?.mediaId?.takeIf { VIDEO_ID.matches(it) } ?: return
        if (id != videoId) {
            videoId = id
            segments = emptyList()
            skipped.clear()
            request?.cancel()
            request = scope.launch {
                val found = withContext(Dispatchers.IO) { fetch(id) }
                if (videoId == id) segments = found
            }
        }
        val position = current.currentPosition
        val segment = segments.firstOrNull {
            it !in skipped && position >= it.startMs && position < it.endMs - POLL_MS
        } ?: return
        // Once each, so seeking back into one plays it.
        skipped += segment
        val duration = current.duration
        if (duration > 0 && segment.endMs >= duration - END_SLACK_MS && current.hasNextMediaItem()) {
            current.seekToNextMediaItem()
        } else {
            current.seekTo(segment.endMs)
        }
    }

    private fun fetch(id: String): List<Segment> = runCatching {
        val prefix = MessageDigest.getInstance("SHA-256").digest(id.toByteArray())
            .take(2).joinToString("") { "%02x".format(it) }
        val url = "https://sponsor.ajay.app/api/skipSegments/$prefix?category=music_offtopic&actionType=skip"
        Http.client.newCall(Request.Builder().url(url).build()).execute().use { response ->
            val body = if (response.isSuccessful) response.body?.string() else null
            if (body == null) emptyList() else parse(body, id)
        }
    }.getOrDefault(emptyList())

    private fun parse(body: String, id: String): List<Segment> =
        Json.parseToJsonElement(body).jsonArray
            .map { it.jsonObject }
            .filter { it["videoID"]?.jsonPrimitive?.content == id }
            .flatMap { it["segments"]?.jsonArray.orEmpty() }
            .mapNotNull { entry ->
                val range = entry.jsonObject["segment"]?.jsonArray ?: return@mapNotNull null
                val start = range.getOrNull(0)?.jsonPrimitive?.doubleOrNull ?: return@mapNotNull null
                val end = range.getOrNull(1)?.jsonPrimitive?.doubleOrNull ?: return@mapNotNull null
                Segment((start * 1000).toLong(), (end * 1000).toLong())
            }

    private companion object {
        const val POLL_MS = 500L
        const val END_SLACK_MS = 2_000L
        val VIDEO_ID = Regex("[A-Za-z0-9_-]{11}")
    }
}
