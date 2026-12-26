package ru.rainedev.sirinmusic.playback

import ru.rainedev.sirinmusic.data.EventReply
import ru.rainedev.sirinmusic.data.Track

enum class AdvanceAction { PLAY_NEXT, STOP, START_RADIO, KEEP_CURRENT }

/**
 * Чем засевать радио после того, как очередь закончилась (например, доиграл
 * альбом) — аналог queueHandoffSeed на вебе. Не нужно семя track_id, если
 * есть альбом/артист: сервер стартует радио «от трека» с самого этого трека,
 * и только что закончивший трек заиграл бы заново.
 */
data class RadioHandoff(val trackId: Long?, val artist: String?, val album: String?)

fun queueRadioHandoff(last: Track): RadioHandoff {
    val album = last.album?.trim()?.takeIf { it.isNotEmpty() }
    if (album != null) {
        val artist = listOfNotNull(last.albumArtist, last.artist)
            .map { it.trim() }
            .firstOrNull { it.isNotEmpty() }
        return RadioHandoff(trackId = null, artist = artist, album = album)
    }
    val artist = last.artist?.trim()?.takeIf { it.isNotEmpty() }
    if (artist != null) return RadioHandoff(trackId = null, artist = artist, album = null)
    return RadioHandoff(trackId = last.key.takeIf { it > 0 }, artist = null, album = null)
}

/** An ended fixed session still owns its list; selecting one of its tracks resumes that list. */
fun fixedResumeIndex(ui: PlayerUi, trackId: Long): Int? =
    if (ui.ended && ui.fixed && ui.sessionId != null)
        ui.queue.indexOfFirst { it.key == trackId }.takeIf { it >= 0 }
    else null

/**
 * Состояние плеера для фиксированного списка, запущенного локально без сервера
 * (оффлайн-запас): очередь заменяется локальной, чужие оценки, контексты и
 * якорь радио сбрасываются. Идентификатор сессии сохраняется — по нему
 * оффлайн-действия досылаются серверу при возврате сети.
 */
fun localFixedQueueUi(ui: PlayerUi, tracks: List<Track>): PlayerUi = ui.copy(
    queue = tracks, fixed = true, ended = false, ratings = emptyMap(),
    ratingPending = emptySet(), contextIds = emptyList(), anchor = null,
)

fun advanceAction(reply: EventReply, wasFixed: Boolean, current: Track? = null): AdvanceAction = when {
    // Older servers omit ignored but still identify the same played impression.
    !reply.ended && current != null && reply.next != null && !current.impressionId.isNullOrBlank() &&
        current.key == reply.next.key && current.impressionId == reply.next.impressionId -> AdvanceAction.KEEP_CURRENT
    reply.next != null && (!reply.ignored || current == null || !sameImpression(current, reply.next)) -> AdvanceAction.PLAY_NEXT
    reply.ignored && !reply.ended -> AdvanceAction.KEEP_CURRENT
    reply.ended || reply.fixed || wasFixed -> AdvanceAction.STOP
    else -> AdvanceAction.START_RADIO
}

private fun sameImpression(current: Track, next: Track): Boolean = current.key == next.key &&
    (current.impressionId.isNullOrBlank() || next.impressionId.isNullOrBlank() || current.impressionId == next.impressionId)
