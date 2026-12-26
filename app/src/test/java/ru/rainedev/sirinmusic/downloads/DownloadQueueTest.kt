package ru.rainedev.sirinmusic.downloads

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import ru.rainedev.sirinmusic.data.Track

/** Чистая логика очереди ручных загрузок: порядок, дедупликация, отмена, пакеты. */
class DownloadQueueTest {
    private fun item(id: Long) =
        DownloadItem(Track(id = id, title = "Track $id"), "https://server.example/api/stream/$id")

    @Test fun queuedTracksAreDeduplicated() {
        val q = DownloadQueue()
        q.enqueue(item(1))
        q.enqueue(item(1))
        assertEquals(1, q.pendingCount)
        assertEquals(DownloadState.QUEUED, q.snapshot().tracks[1])
    }

    @Test fun activeTrackIsNotQueuedAgain() {
        val q = DownloadQueue()
        q.enqueue(item(1))
        q.next()
        q.enqueue(item(1))
        assertEquals(0, q.pendingCount)
        assertEquals(DownloadState.DOWNLOADING, q.snapshot().tracks[1])
    }

    @Test fun doneTracksAreNotDownloadedAgainButFailedOnesAre() {
        val q = DownloadQueue()
        q.enqueue(item(1))
        val first = q.next()!!
        assertFalse(q.complete(first, failed = false))
        q.enqueue(item(1))
        assertEquals(0, q.pendingCount)
        assertEquals(DownloadState.DONE, q.snapshot().tracks[1])

        q.enqueue(item(2))
        val second = q.next()!!
        assertFalse(q.complete(second, failed = true))
        assertEquals(DownloadState.FAILED, q.snapshot().tracks[2])
        q.enqueue(item(2))
        assertEquals(1, q.pendingCount)
        assertEquals(DownloadState.QUEUED, q.snapshot().tracks[2])
    }

    @Test fun nextHandsOutTracksInQueueOrder() {
        val q = DownloadQueue()
        q.enqueue(item(1))
        q.enqueue(item(2))
        q.enqueue(item(3))
        val order = mutableListOf<Long>()
        repeat(3) {
            val next = q.next()!!
            order += next.track.key
            assertEquals(DownloadState.DOWNLOADING, q.snapshot().tracks[next.track.key])
            q.complete(next, failed = false)
        }
        assertEquals(listOf(1L, 2L, 3L), order)
        assertNull(q.next())
    }

    @Test fun cancelQueuedTrackDoesNotTouchIo() {
        val q = DownloadQueue()
        q.enqueue(item(1))
        q.enqueue(item(2))
        assertFalse(q.cancel(1))
        assertEquals(1, q.pendingCount)
        assertNull(q.snapshot().tracks[1])
        assertEquals(2L, q.next()!!.track.key)
    }

    @Test fun cancelActiveTrackRequestsIoCancelAndCompletionIsConsumed() {
        val q = DownloadQueue()
        q.enqueue(item(1))
        val active = q.next()!!
        assertEquals(DownloadState.DOWNLOADING, q.snapshot().tracks[1])
        assertTrue(q.cancel(1))
        assertTrue(q.isCancelRequested(1))
        // Ввод-вывод прерван: результат гасится отменой, состояние не остаётся.
        assertTrue(q.complete(active, failed = true))
        assertNull(q.snapshot().tracks[1])
    }

    @Test fun cancelBeforeWriterStartsSkipsTheTrack() {
        val q = DownloadQueue()
        q.enqueue(item(1))
        q.next()
        q.cancel(1)
        assertTrue(q.takeIfCanceled(1))
        assertNull(q.snapshot().tracks[1])
        assertFalse(q.isCancelRequested(1))
    }

    @Test fun cancelOnFinishedTrackDoesNothing() {
        val q = DownloadQueue()
        q.enqueue(item(1))
        val first = q.next()!!
        q.complete(first, failed = false)
        assertFalse(q.cancel(1))
        assertEquals(DownloadState.DONE, q.snapshot().tracks[1])
    }

    @Test fun cancelBatchRemovesQueuedBatchTracksAndFlagsTheActiveOne() {
        val q = DownloadQueue()
        q.enqueueAll(listOf(item(1), item(2), item(3)), "batch")
        val active = q.next()!!
        assertTrue(q.cancelBatch("batch"))
        assertEquals(0, q.pendingCount)
        val snap = q.snapshot()
        assertNull(snap.tracks[2])
        assertNull(snap.tracks[3])
        assertEquals(DownloadState.DOWNLOADING, snap.tracks[1])
        assertTrue(snap.batches.getValue("batch").active)
        assertTrue(q.complete(active, failed = true))
        val after = q.snapshot()
        assertNull(after.tracks[1])
        assertFalse(after.batches.getValue("batch").active)
    }

    @Test fun cancelBatchWithoutActiveTrackOnlyDropsQueued() {
        val q = DownloadQueue()
        q.enqueueAll(listOf(item(1), item(2)), "batch")
        q.enqueueAll(listOf(item(3)), "other")
        assertFalse(q.cancelBatch("batch"))
        assertEquals(1, q.pendingCount)
        assertEquals(DownloadState.QUEUED, q.snapshot().tracks[3])
        assertNull(q.snapshot().tracks[1])
    }

    @Test fun cancelAllStopsQueuedAndActiveButKeepsFinished() {
        val q = DownloadQueue()
        q.enqueueAll(listOf(item(1), item(2), item(3)), "batch")
        val first = q.next()!!
        q.complete(first, failed = false)
        val second = q.next()!!
        assertTrue(q.cancelAll())
        assertEquals(0, q.pendingCount)
        val snap = q.snapshot()
        assertEquals(DownloadState.DONE, snap.tracks[1])
        assertNull(snap.tracks[3])
        // Активный трек досчитается до отмены и не вернётся в состояние.
        assertTrue(q.complete(second, failed = true))
        assertNull(q.snapshot().tracks[2])
    }

    @Test fun cancelAllWithoutActiveDownloadOnlyClearsQueue() {
        val q = DownloadQueue()
        q.enqueue(item(1))
        q.enqueue(item(2))
        assertFalse(q.cancelAll())
        assertEquals(0, q.pendingCount)
        assertNull(q.snapshot().tracks[1])
    }

    @Test fun batchProgressCountsDoneFailedAndActive() {
        val q = DownloadQueue()
        q.enqueueAll(listOf(item(1), item(2), item(3)), "batch")
        var batch = q.snapshot().batches.getValue("batch")
        assertEquals(3, batch.total)
        assertTrue(batch.active) // всё в очереди
        assertFalse(batch.downloading)

        val a = q.next()!!
        batch = q.snapshot().batches.getValue("batch")
        assertTrue(batch.downloading)
        q.complete(a, failed = false)
        val b = q.next()!!
        q.complete(b, failed = true)
        val c = q.next()!!
        batch = q.snapshot().batches.getValue("batch")
        assertEquals(1, batch.done)
        assertEquals(1, batch.failed)
        assertTrue(batch.active)
        assertTrue(batch.downloading)
        q.complete(c, failed = false)
        q.next() // пусто: рабочий цикл закрыл бы трек
        batch = q.snapshot().batches.getValue("batch")
        assertEquals(2, batch.done)
        assertFalse(batch.active)
        assertFalse(batch.downloading)
    }

    @Test fun enqueueAllReplacesBatchContentsWithoutDuplicatingQueue() {
        val q = DownloadQueue()
        q.enqueueAll(listOf(item(1)), "batch")
        q.enqueueAll(listOf(item(1), item(2)), "batch")
        assertEquals(2, q.snapshot().batches.getValue("batch").total)
        assertEquals(2, q.pendingCount) // трек 1 уже в очереди, добавился только трек 2
    }

    @Test fun emptyBatchIsRemoved() {
        val q = DownloadQueue()
        q.enqueueAll(listOf(item(1)), "batch")
        q.enqueueAll(emptyList(), "batch")
        assertNull(q.snapshot().batches["batch"])
        assertEquals(1, q.pendingCount)
    }

    @Test fun progressFollowsOnlyTheActiveTrack() {
        val q = DownloadQueue()
        q.enqueue(item(1))
        q.enqueue(item(2))
        q.setProgress(2, 10, 100)
        assertNull(q.snapshot().active)
        q.next()
        q.setProgress(1, 40, 100)
        assertEquals(TrackProgress(1, 40, 100), q.snapshot().active)
        q.setProgress(1, 200, -5) // неизвестный размер — totalBytes == -1
        assertEquals(TrackProgress(1, 200, -1), q.snapshot().active)
        q.clearProgress()
        assertNull(q.snapshot().active)
    }

    @Test fun resetForgetsResultsAndLateCompletionCannotResurrectThem() {
        val q = DownloadQueue()
        q.enqueueAll(listOf(item(1), item(2)), "batch")
        val first = q.next()!!
        q.cancel(1)
        q.reset()
        assertNull(q.snapshot().tracks[1])
        assertNull(q.snapshot().batches["batch"])
        // Прерванная загрузка завершилась поздно: результат не воскресает.
        assertFalse(q.complete(first, failed = false))
        assertNull(q.snapshot().tracks[1])
        // Свежая загрузка того же трека не съедается старым флагом отмены.
        q.enqueue(item(1))
        val again = q.next()!!
        assertFalse(q.complete(again, failed = false))
        assertEquals(DownloadState.DONE, q.snapshot().tracks[1])
    }

    @Test fun batchIdsEncodeTheirSource() {
        assertEquals("favorites", FAVORITES_BATCH_ID)
        assertEquals("album:Artist/Album", albumBatchId("Artist", "Album"))
        assertEquals("playlist:42", playlistBatchId(42))
    }

    @Test fun restoreDoneMarksUnknownTracksDoneWithoutTouchingLiveStates() {
        val q = DownloadQueue()
        q.enqueue(item(1))          // QUEUED
        val active = q.next()!!     // DOWNLOADING
        q.complete(active, failed = true) // FAILED
        q.restoreDone(listOf(1, 2, 3))
        val snap = q.snapshot()
        assertEquals(DownloadState.FAILED, snap.tracks[1])   // live state kept
        assertEquals(DownloadState.DONE, snap.tracks[2])     // unknown -> DONE
        assertEquals(DownloadState.DONE, snap.tracks[3])
        // восстановленный DONE не ставится в очередь повторно
        q.enqueue(item(2))
        assertEquals(0, q.pendingCount)
    }

    @Test fun restoreDoneDoesNotOverwriteAnActiveDownload() {
        val q = DownloadQueue()
        q.enqueue(item(1))
        q.next() // DOWNLOADING
        q.restoreDone(listOf(1))
        assertEquals(DownloadState.DOWNLOADING, q.snapshot().tracks[1])
    }

    @Test fun forgetDoneDropsOnlyRestoredDoneStates() {
        val q = DownloadQueue()
        q.restoreDone(listOf(1, 2))
        q.enqueue(item(3)) // QUEUED
        q.forgetDone(listOf(1, 2, 3, 4))
        val snap = q.snapshot()
        assertNull(snap.tracks[1])
        assertNull(snap.tracks[2])
        assertEquals(DownloadState.QUEUED, snap.tracks[3]) // live state kept
        assertNull(snap.tracks[4])
    }

    @Test fun restoredDoneSurvivesResetAndCanBeReDownloaded() {
        val q = DownloadQueue()
        q.restoreDone(listOf(1))
        q.reset()
        assertNull(q.snapshot().tracks[1])
        q.enqueue(item(1))
        assertEquals(1, q.pendingCount)
    }
}
