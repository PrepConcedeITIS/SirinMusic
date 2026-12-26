package ru.rainedev.sirinmusic.playback

import android.content.Context
import android.content.SharedPreferences
import kotlinx.serialization.Serializable
import kotlinx.serialization.decodeFromString
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import ru.rainedev.sirinmusic.data.RadioAnchor
import ru.rainedev.sirinmusic.data.Track
import java.util.UUID

/** Playback mutations that happened while the server was unreachable and must be replayed later. */
@Serializable
data class PendingPlaybackAction(
    val kind: String,
    val sessionId: String? = null,
    val event: PlaybackCloseEvent? = null,
    val track: Track? = null,
    val eventId: String? = null,
    val index: Int = 0,
    val trackId: Long = 0,
) {
    companion object {
        const val CLOSE = "close"
        const val START = "start"
        const val JUMP_INDEX = "jump_index"
        const val JUMP_TRACK = "jump_track"
        const val PREVIOUS = "previous"

        fun close(event: PlaybackCloseEvent) = PendingPlaybackAction(CLOSE, event.sessionId, event = event)
        fun start(sessionId: String?, track: Track, eventId: String = UUID.randomUUID().toString()) =
            PendingPlaybackAction(START, sessionId, track = track, eventId = eventId)
        fun jumpIndex(sessionId: String?, index: Int) = PendingPlaybackAction(JUMP_INDEX, sessionId, index = index)
        fun jumpTrack(sessionId: String?, trackId: Long) = PendingPlaybackAction(JUMP_TRACK, sessionId, trackId = trackId)
        fun previous(sessionId: String?) = PendingPlaybackAction(PREVIOUS, sessionId)
    }
}

/** Everything needed to continue an offline session paused after process death. */
@Serializable
data class LocalPlaybackSnapshot(
    val connectionKey: String = "",
    val sessionId: String? = null,
    val current: Track? = null,
    val queue: List<Track> = emptyList(),
    val fixed: Boolean = false,
    val mode: String = "",
    val maturity: String? = null,
    val anchor: RadioAnchor? = null,
    val stationName: String? = null,
    val positionSec: Double = 0.0,
    val listenedSec: Double = 0.0,
    val repeatOne: Boolean = false,
    val repeatAll: Boolean = false,
    val ended: Boolean = false,
    val history: List<Track> = emptyList(),
    val pendingActions: List<PendingPlaybackAction> = emptyList(),
)

internal object PlaybackSnapshotCodec {
    private val json = Json { ignoreUnknownKeys = true; encodeDefaults = true }
    fun encode(snapshot: LocalPlaybackSnapshot): String = json.encodeToString(snapshot)
    fun decode(text: String): LocalPlaybackSnapshot? =
        runCatching { json.decodeFromString<LocalPlaybackSnapshot>(text) }.getOrNull()
}

internal class PlaybackSnapshotStore(context: Context) {
    private val prefs: SharedPreferences =
        context.applicationContext.getSharedPreferences("sirin_playback", Context.MODE_PRIVATE)

    fun read(): LocalPlaybackSnapshot? =
        prefs.getString(KEY_SNAPSHOT, null)?.let(PlaybackSnapshotCodec::decode)

    fun write(snapshot: LocalPlaybackSnapshot) {
        runCatching { prefs.edit().putString(KEY_SNAPSHOT, PlaybackSnapshotCodec.encode(snapshot)).apply() }
    }

    fun clear() {
        runCatching { prefs.edit().remove(KEY_SNAPSHOT).apply() }
    }

    private companion object {
        const val KEY_SNAPSHOT = "state"
    }
}
