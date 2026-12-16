package ru.rainedev.sirinmusic.playback

import org.junit.Assert.assertEquals
import org.junit.Test

class PlaybackFailuresTest {
    @Test fun pausedBrokenTrackIsNeitherRetriedNorSkipped() {
        val failures = PlaybackFailures()
        repeat(5) { assertEquals(PlaybackFailureAction.SHOW_ERROR, failures.failed(true, false)) }
        assertEquals(PlaybackFailureAction.RETRY_COMPATIBLE, failures.failed(true, true))
    }
    @Test fun transientNetworkFailuresRetryWithBackoffThenGiveUp() {
        val failures = PlaybackFailures()
        repeat(8) {
            assertEquals(PlaybackFailureAction.RETRY_SAME, failures.failed(false, true))
            assertEquals(it + 1, failures.transientAttempt)
        }
        assertEquals(PlaybackFailureAction.SHOW_ERROR, failures.failed(false, true))
        assertEquals(PlaybackFailureAction.SHOW_ERROR, failures.failed(false, true))
        // После отказа сетевые ретраи не возобновляются, но декодерный путь не сломан.
        assertEquals(PlaybackFailureAction.RETRY_COMPATIBLE, failures.failed(true, true))
    }
    @Test fun transientDelayGrowsAndIsCapped() {
        val failures = PlaybackFailures()
        val delays = mutableListOf<Long>()
        repeat(6) { failures.failed(false, true); delays += failures.transientDelayMs() }
        assertEquals(listOf(1000L, 2000L, 4000L, 8000L, 15000L, 15000L), delays)
    }
    @Test fun successfulPlaybackResetsTransientRetries() {
        val failures = PlaybackFailures()
        repeat(7) { assertEquals(PlaybackFailureAction.RETRY_SAME, failures.failed(false, true)) }
        failures.playing()
        assertEquals(PlaybackFailureAction.RETRY_SAME, failures.failed(false, true))
        failures.newTrack()
        assertEquals(PlaybackFailureAction.RETRY_SAME, failures.failed(false, true))
    }
    @Test fun pausedFailuresAreNeverRetriedOrAdvanced() {
        val failures = PlaybackFailures()
        repeat(5) { assertEquals(PlaybackFailureAction.SHOW_ERROR, failures.failed(false, false)) }
        repeat(5) { assertEquals(PlaybackFailureAction.SHOW_ERROR, failures.failed(true, false)) }
    }
    @Test fun retriesCompatibleOncePerTrackAndStopsOnFourthBrokenTrack() {
        val failures = PlaybackFailures()
        repeat(3) {
            assertEquals(PlaybackFailureAction.RETRY_COMPATIBLE, failures.failed(true, true))
            assertEquals(PlaybackFailureAction.ADVANCE, failures.failed(true, true))
            failures.newTrack()
        }
        assertEquals(PlaybackFailureAction.RETRY_COMPATIBLE, failures.failed(true, true))
        assertEquals(PlaybackFailureAction.STOP, failures.failed(true, true))
    }
    @Test fun successfulPlaybackBreaksTheFailureRun() {
        val failures = PlaybackFailures(maxConsecutive = 1)
        assertEquals(PlaybackFailureAction.RETRY_COMPATIBLE, failures.failed(true, true))
        assertEquals(PlaybackFailureAction.ADVANCE, failures.failed(true, true))
        failures.playing()
        failures.newTrack()
        assertEquals(PlaybackFailureAction.RETRY_COMPATIBLE, failures.failed(true, true))
        assertEquals(PlaybackFailureAction.ADVANCE, failures.failed(true, true))
    }
}
