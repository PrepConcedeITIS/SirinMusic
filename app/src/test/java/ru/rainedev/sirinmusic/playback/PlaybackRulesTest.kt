package ru.rainedev.sirinmusic.playback

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import ru.rainedev.sirinmusic.data.EventReply
import ru.rainedev.sirinmusic.data.RadioAnchor
import ru.rainedev.sirinmusic.data.Track

class PlaybackRulesTest {
    @Test fun endedArtistListCanResumeFromAnyTrackWithoutBecomingOneTrackSession() {
        val list = listOf(Track(id = 10, position = 0), Track(id = 20, position = 1), Track(id = 30, position = 2))
        val ended = PlayerUi(current = list.last(), queue = list, fixed = true, ended = true, sessionId = "artist-session")
        assertEquals(0, fixedResumeIndex(ended, 10))
        assertEquals(1, fixedResumeIndex(ended, 20))
        assertEquals(2, fixedResumeIndex(ended, 30))
        assertEquals(null, fixedResumeIndex(ended, 40))
        assertEquals(null, fixedResumeIndex(ended.copy(ended = false), 10))
    }
    @Test fun fixedPlaylistNeverFallsIntoRadio() {
        assertEquals(AdvanceAction.STOP, advanceAction(EventReply(ended = true, fixed = true), true))
        assertEquals(AdvanceAction.STOP, advanceAction(EventReply(), true))
    }
    @Test fun nextTrackWinsAndRadioMayContinue() {
        assertEquals(AdvanceAction.PLAY_NEXT, advanceAction(EventReply(next = Track(id = 42), fixed = true), true))
        assertEquals(AdvanceAction.START_RADIO, advanceAction(EventReply(), false))
        assertEquals(AdvanceAction.STOP, advanceAction(EventReply(ended = true), false))
    }
    @Test fun duplicateCloseKeepsCurrentImpressionAndPosition() {
        val current = Track(id = 42, impressionId = "played-once")
        assertEquals(AdvanceAction.KEEP_CURRENT,
            advanceAction(EventReply(ignored = true, reason = "already_closed", next = current), false, current))
    }
    @Test fun ignoredCloseWithoutNextNeverStartsANewRadioOrStopsAFixedQueue() {
        assertEquals(AdvanceAction.KEEP_CURRENT, advanceAction(EventReply(ignored = true), false, Track(id = 42)))
        assertEquals(AdvanceAction.KEEP_CURRENT, advanceAction(EventReply(ignored = true, fixed = true), true, Track(id = 42)))
    }
    @Test fun ignoredCloseMayReturnTheAuthoritativeNextTrack() {
        assertEquals(AdvanceAction.PLAY_NEXT,
            advanceAction(EventReply(ignored = true, next = Track(id = 43)), false, Track(id = 42)))
        assertEquals(AdvanceAction.STOP, advanceAction(EventReply(ignored = true, ended = true), false, Track(id = 42)))
    }
    @Test fun sameTrackInANewImpressionIsANewPlaybackOccurrence() {
        assertEquals(AdvanceAction.PLAY_NEXT, advanceAction(
            EventReply(ignored = true, next = Track(id = 42, impressionId = "new")), false,
            Track(id = 42, impressionId = "old")))
        assertEquals(AdvanceAction.KEEP_CURRENT, advanceAction(
            EventReply(ignored = true, next = Track(id = 42)), false, Track(id = 42, impressionId = "old")))
    }
    @Test fun queueRadioHandoffSeedsTheFinishedAlbumNotTheFinishedTrack() {
        val last = Track(id = 42, album = "Album", albumArtist = "Various", artist = "Guest")
        // Альбом есть — стартуем радио по альбому, а не по треку (иначе
        // сервер начнёт радио с самого закончившегося трека).
        assertEquals(RadioHandoff(null, "Various", "Album"), queueRadioHandoff(last))
        assertEquals(RadioHandoff(null, "Guest", "Album"), queueRadioHandoff(last.copy(albumArtist = null)))
        // Нет альбома — радио по артисту.
        assertEquals(RadioHandoff(null, "Guest", null), queueRadioHandoff(last.copy(album = "  ")))
        // Совсем без метаданных — единственный допустимый track_id.
        assertEquals(RadioHandoff(42, null, null), queueRadioHandoff(Track(id = 42)))
        assertEquals(RadioHandoff(null, null, null), queueRadioHandoff(Track()))
    }
    @Test fun legacyDuplicateReplyDoesNotRestartAKnownImpression() {
        val current = Track(id = 42, impressionId = "same")
        assertEquals(AdvanceAction.KEEP_CURRENT, advanceAction(EventReply(next = current), false, current))
        // With no impression IDs a normal same-track playlist entry may be a new occurrence.
        assertEquals(AdvanceAction.PLAY_NEXT, advanceAction(EventReply(next = Track(id = 42)), true, Track(id = 42)))
    }

    @Test fun localFixedQueueUiReplacesQueueAndClearsServerContext() {
        val stale = PlayerUi(
            current = Track(id = 99), sessionId = "s1", queue = listOf(Track(id = 1)), fixed = false,
            ratings = mapOf(1L to "like"), ratingPending = setOf(1L), contextIds = listOf("c1"),
            anchor = RadioAnchor(kind = "track", trackId = 99),
        )
        val tracks = listOf(Track(id = 10), Track(id = 20))
        val local = localFixedQueueUi(stale, tracks)
        assertEquals(tracks, local.queue)
        assertEquals(true, local.fixed)
        assertEquals(false, local.ended)
        assertEquals(emptyMap<Long, String>(), local.ratings)
        assertEquals(emptySet<Long>(), local.ratingPending)
        assertEquals(emptyList<String>(), local.contextIds)
        assertNull(local.anchor)
        // the session id is kept so offline actions can be replayed to the server
        assertEquals("s1", local.sessionId)
    }
}
