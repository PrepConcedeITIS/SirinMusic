package ru.rainedev.sirinmusic.playback

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import ru.rainedev.sirinmusic.data.ApiException
import java.io.IOException

/** Retry policy for idempotent playback state/event requests. */
object PlaybackRetry {
    /** Delays before retry attempts 2..N. The final delay is reused after the list ends. */
    val SYNC_DELAYS_MS: LongArray = longArrayOf(1_000L, 2_000L, 4_000L, 8_000L)

    fun delayMs(attempt: Int): Long =
        SYNC_DELAYS_MS[attempt.coerceIn(0, SYNC_DELAYS_MS.lastIndex)]

    /**
     * Network errors and transient server failures are worth retrying. 401/403/404 and
     * other client errors are not; 404 has a separate "sync unavailable" meaning here.
     */
    fun isTransient(error: Throwable): Boolean = when (error) {
        is ApiException -> error.code == 408 || error.code == 429 || error.code >= 500
        is IOException -> true
        else -> false
    }

    /**
     * Runs [block], retrying transient failures with exponential backoff.
     *
     * Returns null when [stillWanted] becomes false (playback was replaced/paused while
     * retrying), so callers can silently abandon stale sync work. Otherwise the last
     * failure is rethrown after [maxRetries] retries are exhausted.
     */
    suspend fun <T> run(
        maxRetries: Int = SYNC_DELAYS_MS.size,
        stillWanted: () -> Boolean = { true },
        sleep: suspend (Long) -> Unit = { delay(it) },
        onRetry: (attempt: Int, delayMs: Long, error: Exception) -> Unit = { _, _, _ -> },
        block: suspend () -> T,
    ): T? {
        var retry = 0
        while (true) {
            if (!stillWanted()) return null
            try {
                return block()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                if (!stillWanted()) return null
                if (!isTransient(e) || retry >= maxRetries) throw e
                val wait = delayMs(retry)
                retry++
                onRetry(retry, wait, e)
                sleep(wait)
            }
        }
    }
}
