package ru.rainedev.sirinmusic.playback

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import ru.rainedev.sirinmusic.data.Track

class OfflinePlaybackTest {
    private fun track(id: Long, position: Int? = null) = Track(id = id, title = "Track $id", position = position)

    private fun fixedTracks() = listOf(track(10, 0), track(20, 1), track(30, 2))

    @Test fun fixedUpcomingSkipsCurrentAndWrapsOnlyForRepeatAll() {
        val list = fixedTracks()
        val ui = PlayerUi(current = list[1], queue = list, fixed = true)
        assertEquals(listOf(list[2]), OfflinePlayback.upcoming(ui, 3))
        assertEquals(listOf(list[2], list[0]), OfflinePlayback.upcoming(ui.copy(repeatAll = true), 5))
        assertEquals(listOf(list[0], list[1]), OfflinePlayback.upcoming(
            ui.copy(current = list[2], repeatAll = true), 5))
        assertEquals(emptyList<Track>(), OfflinePlayback.upcoming(ui, 0))
    }

    @Test fun radioUpcomingUsesTheUpcomingQueueOnly() {
        val upcoming = listOf(track(20), track(30), track(40), track(50))
        val ui = PlayerUi(current = track(10), queue = upcoming)
        assertEquals(upcoming.take(3), OfflinePlayback.upcoming(ui, 3))
    }

    @Test fun fixedNextCandidatesFollowListOrderAndWrapWithRepeatAll() {
        val list = fixedTracks()
        val first = PlayerUi(current = list[0], queue = list, fixed = true)
        val normal = OfflinePlayback.nextCandidates(first)
        assertEquals(listOf(20L, 30L), normal.map { it.track.key })
        assertEquals(listOf(1, 2), normal.map { it.queueIndex })
        assertTrue(normal.all { !it.ui.ended && it.ui.current == it.track })

        val last = PlayerUi(current = list[2], queue = list, fixed = true)
        assertEquals(emptyList<OfflineStep>(), OfflinePlayback.nextCandidates(last))

        val repeat = PlayerUi(current = list[2], queue = list, fixed = true, repeatAll = true)
        assertEquals(listOf(10L, 20L), OfflinePlayback.nextCandidates(repeat).map { it.track.key })

        val middle = PlayerUi(current = list[1], queue = list, fixed = true, repeatAll = true)
        assertEquals(listOf(30L, 10L), OfflinePlayback.nextCandidates(middle).map { it.track.key })
    }

    @Test fun radioNextCandidatesConsumeUpcomingOneByOne() {
        val current = track(10)
        val upcoming = listOf(track(20), track(30), track(40))
        val ui = PlayerUi(current = current, queue = upcoming)
        val steps = OfflinePlayback.nextCandidates(ui)
        assertEquals(listOf(20L, 30L, 40L), steps.map { it.track.key })
        assertEquals(listOf(30L, 40L), steps[0].ui.queue.map { it.key })
        assertEquals(listOf(40L), steps[1].ui.queue.map { it.key })
        assertEquals(emptyList<Track>(), steps[2].ui.queue)
        assertEquals(upcoming, ui.queue)
    }

    @Test fun jumpSelectsVisibleFixedEntryByTrackOrIndex() {
        val list = fixedTracks()
        val ui = PlayerUi(current = list[0], queue = list, fixed = true)
        val byTrack = OfflinePlayback.jump(ui, trackId = 30, index = null)
        assertEquals(30L, byTrack?.track?.key)
        assertEquals(2, byTrack?.queueIndex)
        assertEquals(list, byTrack?.ui?.queue)

        val byIndex = OfflinePlayback.jump(ui, trackId = null, index = 1)
        assertEquals(20L, byIndex?.track?.key)
        assertEquals(1, byIndex?.queueIndex)

        // Track id wins over index, like server Jump().
        val mixed = OfflinePlayback.jump(ui, trackId = 30, index = 0)
        assertEquals(30L, mixed?.track?.key)
        val staleIndex = OfflinePlayback.jump(ui, trackId = 10, index = 2)
        assertEquals(10L, staleIndex?.track?.key)
        assertNull(OfflinePlayback.jump(ui, trackId = 99, index = null))
    }

    @Test fun radioJumpConsumesUpcomingPrefixAndRejectsCurrentOrMissing() {
        val upcoming = listOf(track(20), track(30), track(40))
        val ui = PlayerUi(current = track(10), queue = upcoming)
        val byTrack = OfflinePlayback.jump(ui, trackId = 30, index = null)
        assertEquals(30L, byTrack?.track?.key)
        assertEquals(listOf(40L), byTrack?.ui?.queue?.map { it.key })
        assertEquals(1, byTrack?.queueIndex)

        val byIndex = OfflinePlayback.jump(ui, trackId = null, index = 0)
        assertEquals(20L, byIndex?.track?.key)
        assertEquals(listOf(30L, 40L), byIndex?.ui?.queue?.map { it.key })
        val byTrackWithIndex = OfflinePlayback.jump(ui, trackId = 30, index = 0)
        assertEquals(30L, byTrackWithIndex?.track?.key)
        assertEquals(listOf(40L), byTrackWithIndex?.ui?.queue?.map { it.key })
        assertNull(OfflinePlayback.jump(ui, trackId = 10, index = null))
        assertNull(OfflinePlayback.jump(ui, trackId = 99, index = null))
        assertNull(OfflinePlayback.jump(ui, trackId = null, index = 9))
    }

    @Test fun previousFixedMovesBackAndWrapsOnlyAtTheStartWithRepeatAll() {
        val list = fixedTracks()
        val middle = PlayerUi(current = list[1], queue = list, fixed = true)
        val step = OfflinePlayback.previous(middle, emptyList())
        assertEquals(10L, step?.track?.key)
        assertEquals(0, step?.queueIndex)
        assertNull(OfflinePlayback.previous(middle.copy(current = list[0]), emptyList()))

        val wrap = OfflinePlayback.previous(middle.copy(current = list[0], repeatAll = true), emptyList())
        assertEquals(30L, wrap?.track?.key)
        assertEquals(2, wrap?.queueIndex)
        assertFalse(OfflinePlayback.isFixedFirst(middle))
        assertTrue(OfflinePlayback.isFixedFirst(middle.copy(current = list[0])))
    }

    @Test fun previousRadioUsesHistoryAndKeepsCurrentAtQueueFront() {
        val current = track(30)
        val history = listOf(track(10), track(20))
        val ui = PlayerUi(current = current, queue = listOf(track(40)))
        val step = OfflinePlayback.previous(ui, history)
        assertEquals(20L, step?.track?.key)
        assertEquals(listOf(current, track(40)), step?.ui?.queue)
        assertNull(OfflinePlayback.previous(ui, emptyList()))
    }

    @Test fun fixedIndexPrefersPositionAndFallsBackToTrackKey() {
        val withPositions = fixedTracks()
        assertEquals(1, OfflinePlayback.fixedIndex(PlayerUi(current = withPositions[1], queue = withPositions, fixed = true)))
        val noPositions = listOf(track(10), track(30))
        assertEquals(1, OfflinePlayback.fixedIndex(PlayerUi(current = track(30), queue = noPositions, fixed = true)))
        assertNull(OfflinePlayback.fixedIndex(PlayerUi(current = track(99), queue = noPositions, fixed = true)))
        assertNull(OfflinePlayback.fixedIndex(PlayerUi(current = null, queue = noPositions, fixed = true)))
    }
}
