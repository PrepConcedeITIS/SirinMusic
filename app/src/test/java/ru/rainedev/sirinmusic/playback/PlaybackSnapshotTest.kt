package ru.rainedev.sirinmusic.playback

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import ru.rainedev.sirinmusic.data.RadioAnchor
import ru.rainedev.sirinmusic.data.Track

class PlaybackSnapshotTest {
    @Test fun codecRoundTripsQueueHistoryAnchorAndPendingActions() {
        val current = Track(id = 30, title = "Current", position = 2, impressionId = "imp-30")
        val queue = listOf(
            Track(id = 10, title = "First", position = 0),
            Track(id = 20, title = "Second", position = 1),
            current,
        )
        val close = PendingPlaybackClose { "close-1" }.event(
            "skip", "session-1", current, 12.5, 180.0, 4.0, "skipped",
        )
        val snapshot = LocalPlaybackSnapshot(
            connectionKey = "https://music.example#42#client",
            sessionId = "session-1",
            current = current,
            queue = queue,
            fixed = true,
            mode = "playlist",
            maturity = "mature",
            anchor = RadioAnchor(kind = "artist", trackId = 10, artist = "Artist", proximity = "near"),
            stationName = "Artist radio",
            positionSec = 12.5,
            listenedSec = 4.0,
            repeatOne = false,
            repeatAll = true,
            ended = false,
            history = listOf(Track(id = 40, title = "History")),
            pendingActions = listOf(
                PendingPlaybackAction.close(close),
                PendingPlaybackAction.start("session-1", current, eventId = "start-1"),
                PendingPlaybackAction.jumpIndex("session-1", 1),
                PendingPlaybackAction.jumpTrack("session-1", 20),
                PendingPlaybackAction.previous("session-1"),
            ),
        )
        val encoded = PlaybackSnapshotCodec.encode(snapshot)
        val decoded = PlaybackSnapshotCodec.decode(encoded)
        assertEquals(snapshot, decoded)
    }

    @Test fun pendingActionFactoriesCarryOnlyTheirFields() {
        val current = Track(id = 30, title = "Current")
        val start = PendingPlaybackAction.start("s", current, eventId = "evt")
        assertEquals(PendingPlaybackAction.START, start.kind)
        assertEquals("s", start.sessionId)
        assertEquals(current, start.track)
        assertEquals("evt", start.eventId)
        assertEquals(0, start.index)
        assertEquals(0L, start.trackId)

        val jumpIndex = PendingPlaybackAction.jumpIndex("s", 4)
        assertEquals(PendingPlaybackAction.JUMP_INDEX, jumpIndex.kind)
        assertEquals(4, jumpIndex.index)

        val jumpTrack = PendingPlaybackAction.jumpTrack("s", 77)
        assertEquals(PendingPlaybackAction.JUMP_TRACK, jumpTrack.kind)
        assertEquals(77L, jumpTrack.trackId)

        val previous = PendingPlaybackAction.previous("s")
        assertEquals(PendingPlaybackAction.PREVIOUS, previous.kind)
        assertEquals("s", previous.sessionId)
    }

    @Test fun startFactoryGeneratesIndependentEventIds() {
        val current = Track(id = 30)
        val first = PendingPlaybackAction.start("s", current)
        val second = PendingPlaybackAction.start("s", current)
        assertTrue(first.eventId.orEmpty().isNotEmpty())
        assertTrue(second.eventId.orEmpty().isNotEmpty())
        assertEquals(false, first.eventId == second.eventId)
    }

    @Test fun codecRejectsCorruptOrEmptyPayloads() {
        assertNull(PlaybackSnapshotCodec.decode(""))
        assertNull(PlaybackSnapshotCodec.decode("{"))
        assertNull(PlaybackSnapshotCodec.decode("""{"connectionKey":42}"""))
    }

    @Test fun decodeIgnoresUnknownFutureFieldsAndDefaults() {
        val decoded = PlaybackSnapshotCodec.decode("""{"connectionKey":"k","sessionId":"s","future":true}""")
        assertEquals("k", decoded?.connectionKey)
        assertEquals("s", decoded?.sessionId)
        assertEquals(emptyList<Track>(), decoded?.queue)
        assertEquals(false, decoded?.fixed)
        assertTrue(decoded?.pendingActions.isNullOrEmpty())
    }
}
