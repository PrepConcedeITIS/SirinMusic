package ru.rainedev.sirinmusic.playback

enum class PlaybackFailureAction { SHOW_ERROR, RETRY_COMPATIBLE, RETRY_SAME, ADVANCE, STOP }

/**
 * Decoder failures may recover; a paused track is never retried or skipped.
 * Transient network failures (screen-off Wi-Fi hiccups, Doze, server restart)
 * are re-opened from the same position with backoff instead of killing playback —
 * that is the usual reason music "periodically stops in the background".
 */
class PlaybackFailures(private val maxConsecutive: Int = 3, private val maxTransientRetries: Int = 8) {
    private var compatibleTried = false
    private var consecutive = 0
    private var transientRetries = 0

    /** Transient retry number granted by the last [failed] call; 0 when none. */
    var transientAttempt = 0
        private set

    fun failed(mediaFailure: Boolean, playbackRequested: Boolean): PlaybackFailureAction {
        transientAttempt = 0
        if (!playbackRequested) return PlaybackFailureAction.SHOW_ERROR
        if (mediaFailure) {
            if (!compatibleTried) {
                compatibleTried = true
                return PlaybackFailureAction.RETRY_COMPATIBLE
            }
            consecutive++
            return if (consecutive > maxConsecutive) PlaybackFailureAction.STOP else PlaybackFailureAction.ADVANCE
        }
        if (transientRetries >= maxTransientRetries) return PlaybackFailureAction.SHOW_ERROR
        transientRetries++
        transientAttempt = transientRetries
        return PlaybackFailureAction.RETRY_SAME
    }

    /** Backoff before a transient retry: 1s, 2s, 4s … capped at 15s. */
    fun transientDelayMs(): Long = (1000L shl (transientAttempt - 1).coerceIn(0, 4)).coerceAtMost(15_000L)

    fun newTrack() { compatibleTried = false; transientRetries = 0 }
    fun playing() { consecutive = 0; transientRetries = 0 }
    fun reset() { newTrack(); consecutive = 0 }
}
