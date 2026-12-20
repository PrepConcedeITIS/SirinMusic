package ru.rainedev.sirinmusic.playback

import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import ru.rainedev.sirinmusic.data.ApiException
import java.io.IOException

class PlaybackRetryTest {
    @Test fun delaysGrowAndStayCapped() {
        assertEquals(listOf(1_000L, 2_000L, 4_000L, 8_000L, 8_000L),
            (0..4).map { PlaybackRetry.delayMs(it) })
        assertEquals(1_000L, PlaybackRetry.delayMs(-1))
    }

    @Test fun networkAndTransientHttpErrorsAreRetried() {
        assertTrue(PlaybackRetry.isTransient(IOException("offline")))
        assertTrue(PlaybackRetry.isTransient(ApiException(408, "timeout")))
        assertTrue(PlaybackRetry.isTransient(ApiException(429, "rate")))
        assertTrue(PlaybackRetry.isTransient(ApiException(500, "server")))
        assertTrue(PlaybackRetry.isTransient(ApiException(503, "unavailable")))
    }

    @Test fun clientErrorsAreNotRetried() {
        assertFalse(PlaybackRetry.isTransient(ApiException(400, "bad")))
        assertFalse(PlaybackRetry.isTransient(ApiException(401, "unauthorized")))
        assertFalse(PlaybackRetry.isTransient(ApiException(403, "forbidden")))
        assertFalse(PlaybackRetry.isTransient(ApiException(404, "missing")))
        assertFalse(PlaybackRetry.isTransient(IllegalStateException("bad data")))
    }

    @Test fun retriesTransientFailureWithBackoffThenSucceeds() = runBlocking {
        var calls = 0
        val delays = mutableListOf<Long>()
        val retries = mutableListOf<Int>()
        val result = PlaybackRetry.run(
            sleep = { delays += it },
            onRetry = { attempt, _, _ -> retries += attempt },
        ) {
            calls++
            if (calls < 3) throw IOException("offline")
            "ok"
        }
        assertEquals("ok", result)
        assertEquals(3, calls)
        assertEquals(listOf(1_000L, 2_000L), delays)
        assertEquals(listOf(1, 2), retries)
    }

    @Test fun givesUpAfterMaxRetriesAndRethrowsLastError() = runBlocking {
        var calls = 0
        try {
            PlaybackRetry.run(maxRetries = 2, sleep = {}) {
                calls++
                throw IOException("still offline")
            }
            fail("Expected IOException")
        } catch (e: IOException) {
            assertEquals("still offline", e.message)
        }
        assertEquals(3, calls)
    }

    @Test fun clientErrorsFailImmediatelyWithoutRetry() = runBlocking {
        var calls = 0
        try {
            PlaybackRetry.run(sleep = {}) {
                calls++
                throw ApiException(404, "missing")
            }
            fail("Expected ApiException")
        } catch (e: ApiException) {
            assertEquals(404, e.code)
        }
        assertEquals(1, calls)
    }

    @Test fun stopsWhenWorkIsNoLongerWanted() = runBlocking {
        var calls = 0
        var wanted = true
        val result = PlaybackRetry.run(
            stillWanted = { wanted },
            sleep = { wanted = false },
        ) {
            calls++
            throw IOException("offline")
        }
        assertNull(result)
        assertEquals(1, calls)
    }
}
