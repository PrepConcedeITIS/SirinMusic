package ru.rainedev.sirinmusic.playback

import ru.rainedev.sirinmusic.data.RadioAnchor
import ru.rainedev.sirinmusic.data.Track

data class PlayerUi(
    val current: Track? = null,
    val queue: List<Track> = emptyList(),
    val sessionId: String? = null,
    val contextIds: List<String> = emptyList(),
    val maturity: String? = null,
    val mode: String = "",
    val isPlaying: Boolean = false,
    val busy: Boolean = false,
    val error: String? = null,
    val favorites: Set<Long> = emptySet(),
    val ratings: Map<Long, String> = emptyMap(),
    val ratingPending: Set<Long> = emptySet(),
    val fixed: Boolean = false,
    val ended: Boolean = false,
    val repeatOne: Boolean = false,
    val repeatAll: Boolean = false,
    /** Якорь радио-сессии; null вне радио или без якоря — тогда «ближе/шире» скрыты. */
    val anchor: RadioAnchor? = null,
    val stationName: String? = null,
)

/**
 * Прогресс трека — отдельный от PlayerUi поток (PlaybackController.progress):
 * тикер каждые 500 мс не должен пересобирать экраны со списками.
 */
data class PlaybackProgress(
    val positionSec: Double = 0.0,
    val durationSec: Double = 0.0,
)
