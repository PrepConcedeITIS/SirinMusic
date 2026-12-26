package ru.rainedev.sirinmusic.downloads

import ru.rainedev.sirinmusic.data.Track

/** Ручная загрузка трека в кеш музыки: состояние одного трека для UI. */
enum class DownloadState { QUEUED, DOWNLOADING, DONE, FAILED }

/** Трек в очереди загрузок: url вычислен на момент постановки в очередь. */
data class DownloadItem(val track: Track, val url: String)

/** Прогресс пакетной загрузки (альбом, плейлист, избранное) для кнопки-состояния. */
data class BatchProgress(
    val id: String,
    val total: Int,
    val done: Int,
    val failed: Int,
    /** В пакете есть треки в очереди или в загрузке — кнопка показывает отмену. */
    val active: Boolean,
    /** Сейчас качается трек из этого пакета — доступны байтовые проценты. */
    val downloading: Boolean,
)

/** Байтовый прогресс активного трека; totalBytes == -1 — размер неизвестен. */
data class TrackProgress(val trackId: Long, val bytesCached: Long, val totalBytes: Long)

data class DownloadsState(
    val tracks: Map<Long, DownloadState> = emptyMap(),
    val batches: Map<String, BatchProgress> = emptyMap(),
    val active: TrackProgress? = null,
)

const val FAVORITES_BATCH_ID = "favorites"
fun albumBatchId(artist: String, album: String): String = "album:$artist/$album"
fun playlistBatchId(id: Long): String = "playlist:$id"

/**
 * Чистая логика очереди загрузок без Android и сети: порядок, дедупликация,
 * отмена и прогресс пакетов. Все вызовы идут под мьютексом [TrackDownloads].
 *
 * Отмена активного трека не обрывает сокет сама: очередь помечает трек, а
 * [TrackDownloads] дёргает CacheWriter.cancel() — тот прервёт чтение между
 * буферами и бросит InterruptedIOException, который погасит результат ниже.
 */
internal class DownloadQueue {
    private val states = LinkedHashMap<Long, DownloadState>()
    private val pending = ArrayDeque<DownloadItem>()
    private val batches = LinkedHashMap<String, List<Long>>()
    private val cancelRequested = mutableSetOf<Long>()
    private var current: DownloadItem? = null
    private var progress: TrackProgress? = null

    val activeTrackId: Long? get() = current?.track?.key
    val pendingCount: Int get() = pending.size

    /** Состояния, при которых повторная постановка в очередь ничего не добавляет. */
    private fun skipEnqueue(state: DownloadState?) =
        state == DownloadState.QUEUED || state == DownloadState.DOWNLOADING || state == DownloadState.DONE

    fun enqueue(item: DownloadItem) {
        val id = item.track.key
        if (skipEnqueue(states[id])) return
        states[id] = DownloadState.QUEUED
        pending.add(item)
    }

    /** Пакетная загрузка: список треков заменяет состав пакета, уже скачанные не повторяются. */
    fun enqueueAll(items: List<DownloadItem>, batchId: String) {
        val unique = items.distinctBy { it.track.key }
        if (unique.isEmpty()) batches.remove(batchId) else batches[batchId] = unique.map { it.track.key }
        unique.forEach { enqueue(it) }
    }

    fun next(): DownloadItem? {
        if (pending.isEmpty()) {
            current = null
            return null
        }
        val item = pending.removeFirst()
        current = item
        states[item.track.key] = DownloadState.DOWNLOADING
        return item
    }

    /** @return true когда нужен обрыв активного ввода-вывода (CacheWriter.cancel()). */
    fun cancel(trackId: Long): Boolean {
        val queued = pending.firstOrNull { it.track.key == trackId }
        if (queued != null) {
            pending.remove(queued)
            states.remove(trackId)
            return false
        }
        return flagActiveIfDownloading(trackId)
    }

    fun cancelBatch(batchId: String): Boolean {
        val ids = batches[batchId].orEmpty().toSet()
        pending.removeAll { it.track.key in ids }
        states.entries.removeAll { it.key in ids && it.value == DownloadState.QUEUED }
        val activeId = current?.track?.key
        return activeId != null && activeId in ids && flagActiveIfDownloading(activeId)
    }

    fun cancelAll(): Boolean {
        pending.clear()
        states.entries.removeAll { it.value == DownloadState.QUEUED }
        return flagActiveIfDownloading(current?.track?.key)
    }

    private fun flagActiveIfDownloading(trackId: Long?): Boolean {
        val id = trackId ?: return false
        if (states[id] != DownloadState.DOWNLOADING) return false
        cancelRequested += id
        return true
    }

    fun isCancelRequested(id: Long): Boolean = id in cancelRequested

    fun takeIfCanceled(id: Long): Boolean =
        if (cancelRequested.remove(id)) {
            states.remove(id)
            true
        } else false

    /**
     * Итог загрузки. Отмена важнее результата: запрос отмены гасит и успех
     * (файл всё равно может докачаться в кеш). [item] сверяется по ссылке —
     * поздний результат после [reset] не оживляет состояние.
     *
     * @return true когда результат погашен запросом отмены.
     */
    fun complete(item: DownloadItem, failed: Boolean): Boolean {
        if (current !== item) return false
        if (cancelRequested.remove(item.track.key)) {
            states.remove(item.track.key)
            return true
        }
        states[item.track.key] = if (failed) DownloadState.FAILED else DownloadState.DONE
        return false
    }

    fun setProgress(trackId: Long, bytesCached: Long, totalBytes: Long) {
        if (current?.track?.key != trackId) return
        progress = TrackProgress(trackId, bytesCached, if (totalBytes > 0) totalBytes else -1L)
    }

    fun clearProgress() {
        progress = null
    }

    /**
     * Восстановление сохранённого «скачано» после перезапуска процесса.
     * Состояния живых треков (в очереди, качается, ошибка) не трогаем —
     * повторная постановка такого трека в очередь остаётся возможной.
     */
    fun restoreDone(ids: Collection<Long>) {
        ids.forEach { id -> if (states[id] == null) states[id] = DownloadState.DONE }
    }

    /** Убрать восстановленное «скачано» трека, которого кеш больше не отдаёт. */
    fun forgetDone(ids: Collection<Long>) {
        val doomed = ids.toSet()
        states.entries.removeAll { it.key in doomed && it.value == DownloadState.DONE }
    }

    /**
     * Кеш музыки очищен в настройках: результаты устарели. Отложенный итог
     * старой загрузки не оживляет состояние — [complete] сверяет объект по
     * ссылке, а флаги отмены здесь же сбрасываются, чтобы свежая загрузка
     * того же трека не была «съедена» старым запросом отмены.
     */
    fun reset() {
        states.clear()
        pending.clear()
        batches.clear()
        progress = null
        current = null
        cancelRequested.clear()
    }

    fun snapshot(): DownloadsState = DownloadsState(
        tracks = states.toMap(),
        batches = batches.mapValues { (id, ids) ->
            val itemStates = ids.map { states[it] }
            val currentId = current?.track?.key
            BatchProgress(
                id = id,
                total = ids.size,
                done = itemStates.count { it == DownloadState.DONE },
                failed = itemStates.count { it == DownloadState.FAILED },
                active = itemStates.any { it == DownloadState.QUEUED || it == DownloadState.DOWNLOADING },
                downloading = currentId != null && currentId in ids,
            )
        },
        active = progress,
    )
}
