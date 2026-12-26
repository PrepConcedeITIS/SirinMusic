package ru.rainedev.sirinmusic.playback

import ru.rainedev.sirinmusic.data.Track

/** A locally selected track together with the queue state it produces. */
data class OfflineStep(val track: Track, val ui: PlayerUi, val queueIndex: Int? = null)

/**
 * Queue navigation that does not need the server. The server remains the source
 * of truth while it is reachable; these rules only drive playback from the
 * queue already known to the client when a request fails because the device is
 * offline.
 *
 * Fixed sessions store the complete list in [PlayerUi.queue]; radio sessions
 * store only the upcoming tracks there.
 */
object OfflinePlayback {

    fun fixedIndex(ui: PlayerUi): Int? = fixedCurrentIndex(ui)

    private fun fixedCurrentIndex(ui: PlayerUi): Int? {
        val current = ui.current ?: return null
        val byPosition = current.position?.let { position ->
            ui.queue.indexOfFirst { it.position == position }
        } ?: -1
        if (byPosition >= 0) return byPosition
        return ui.queue.indexOfFirst { it.key == current.key }.takeIf { it >= 0 }
    }

    fun isFixedFirst(ui: PlayerUi): Boolean {
        val index = fixedCurrentIndex(ui) ?: return false
        return index == 0 && ui.queue.isNotEmpty()
    }

    /** Upcoming tracks in playback order, bounded to [count] entries (for prefetching). */
    fun upcoming(ui: PlayerUi, count: Int): List<Track> {
        if (count <= 0) return emptyList()
        if (!ui.fixed) return ui.queue.take(count)
        val queue = ui.queue
        val index = fixedCurrentIndex(ui) ?: return emptyList()
        val after = queue.drop(index + 1)
        val ordered = if (ui.repeatAll && queue.size > 1) after + queue.take(index) else after
        return ordered.take(count)
    }

    /**
     * Every track that may play next, in order. A fixed list with repeat-all
     * wraps once; radio tracks are consumed from the front of the queue.
     */
    fun nextCandidates(ui: PlayerUi): List<OfflineStep> {
        if (ui.fixed) {
            val queue = ui.queue
            val index = fixedCurrentIndex(ui) ?: return emptyList()
            val indices = buildList {
                for (i in index + 1 until queue.size) add(i)
                if (ui.repeatAll && queue.size > 1) {
                    for (i in 0 until index) add(i)
                }
            }
            return indices.map { i ->
                OfflineStep(queue[i], ui.copy(current = queue[i], ended = false), queueIndex = i)
            }
        }
        return ui.queue.mapIndexed { i, track ->
            OfflineStep(track, ui.copy(current = track, queue = ui.queue.drop(i + 1), ended = false), queueIndex = i)
        }
    }

    /** Jump to a visible queue entry while offline. */
    fun jump(ui: PlayerUi, trackId: Long?, index: Int?): OfflineStep? {
        if (ui.fixed) {
            val queue = ui.queue
            val fixedIndex = when {
                index != null && index in queue.indices &&
                    (trackId == null || trackId <= 0 || queue[index].key == trackId) -> index
                trackId != null && trackId > 0 -> queue.indexOfFirst { it.key == trackId }
                else -> -1
            }
            if (fixedIndex !in queue.indices) return null
            val track = queue[fixedIndex]
            return OfflineStep(track, ui.copy(current = track, ended = false), queueIndex = fixedIndex)
        }
        val queue = ui.queue
        val radioIndex = when {
            index != null && index in queue.indices &&
                (trackId == null || trackId <= 0 || queue[index].key == trackId) -> index
            trackId != null && trackId > 0 -> queue.indexOfFirst { it.key == trackId }
            else -> -1
        }
        if (radioIndex !in queue.indices) return null
        val track = queue[radioIndex]
        return OfflineStep(track, ui.copy(current = track, queue = queue.drop(radioIndex + 1), ended = false), queueIndex = radioIndex)
    }

    /**
     * Previous track locally. Fixed queues know the preceding entry; radio
     * queues use the tracks this client has already played in the session.
     */
    fun previous(ui: PlayerUi, history: List<Track>): OfflineStep? {
        if (ui.fixed) {
            val queue = ui.queue
            val index = fixedCurrentIndex(ui) ?: return null
            val previousIndex = when {
                index > 0 -> index - 1
                ui.repeatAll && queue.size > 1 -> queue.lastIndex
                else -> return null
            }
            val target = queue[previousIndex]
            return OfflineStep(target, ui.copy(current = target, ended = false), queueIndex = previousIndex)
        }
        val target = history.lastOrNull() ?: return null
        val current = ui.current
        val queue = if (current != null && current.key != target.key) listOf(current) + ui.queue else ui.queue
        return OfflineStep(target, ui.copy(current = target, queue = queue, ended = false))
    }
}
