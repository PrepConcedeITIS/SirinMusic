package ru.rainedev.sirinmusic.downloads

import android.net.Uri
import android.os.SystemClock
import androidx.media3.common.C
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DataSpec
import androidx.media3.datasource.cache.CacheDataSource
import androidx.media3.datasource.cache.CacheWriter
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import ru.rainedev.sirinmusic.AppLog
import ru.rainedev.sirinmusic.data.ApiException
import ru.rainedev.sirinmusic.data.MusikApi
import ru.rainedev.sirinmusic.data.Settings
import ru.rainedev.sirinmusic.data.Track
import ru.rainedev.sirinmusic.playback.AudioCache
import ru.rainedev.sirinmusic.playback.AuthenticatedDataSourceFactory

/**
 * Ручные загрузки музыки в кеш ([AudioCache]): трек, альбом, плейлист или
 * избранное. Загрузки идут по одной (как префетч очереди), файл докачивается
 * через CacheDataSource — прерванную загрузку можно повторить, кеш продолжит
 * с последнего байта. Живёт на уровне приложения: экраны только читают
 * [state], [records] и дёргают enqueue/cancel.
 *
 * Включённое кеширование музыки — условие показа кнопок загрузки в UI; сам
 * менеджер про настройку не знает и размер кеша уважает (trimTo после трека).
 * Завершённые загрузки сохраняются ([DownloadRecordStore]): после перезапуска
 * процесса «скачано» восстанавливается и сверяется с кешом.
 */
@androidx.annotation.OptIn(markerClass = [UnstableApi::class])
class TrackDownloads(
    private val api: MusikApi,
    private val audioCache: AudioCache,
    private val settings: Settings,
    private val store: DownloadRecordStore,
) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val queue = DownloadQueue()
    private val mutex = Mutex()
    private var worker: Job? = null

    @Volatile private var activeWriter: CacheWriter? = null
    @Volatile private var lastProgressEmit = 0L

    private val _state = MutableStateFlow(DownloadsState())
    val state: StateFlow<DownloadsState> = _state.asStateFlow()

    private val _records = MutableStateFlow(store.read())

    /** Зеркало записей хранилища: раздел «Скачанное» в библиотеке читает его. */
    val records: StateFlow<List<DownloadRecord>> = _records.asStateFlow()

    /** Источник только для загрузок: тот же паттерн, что prefetchSource в плеере. */
    private val downloadSource by lazy {
        CacheDataSource(audioCache.cache, AuthenticatedDataSourceFactory(api).createDataSource(),
            CacheDataSource.FLAG_IGNORE_CACHE_ON_ERROR)
    }

    init {
        // Отозванный токен обречёт всю очередь на 401 — гасим её, а не повторяем.
        scope.launch { api.unauthorized.collect { cancelAll() } }
        restoreCompleted()
        scope.launch(Dispatchers.IO) { enrichMetadata() }
    }

    /**
     * После перезапуска процесса «скачано» берётся из сохранённых записей:
     * сразу сеем DONE (конструкция однопоточна, мьютекс ещё не нужен), а фоном
     * сверяемся с кешем и убираем записи, которые он больше не отдаёт —
     * стёртые очисткой кеша или оставшиеся от другого сервера (URL выводится
     * из текущего адреса, под новым кеш чужого не лежит). Скачанные треки
     * закреплены в кеше (pin) — лимит их не вытесняет.
     *
     * Запись без выводимого URL (пользователь не вошёл, адрес пуст) не
     * проверяется и не удаляется: её сверят следующий запуск или
     * [revalidate] после входа.
     */
    private fun restoreCompleted() {
        val saved = store.read()
        _records.value = saved
        if (saved.isEmpty()) return
        val known = saved.mapNotNull { record ->
            runCatching { record to api.url(record.streamPath) }.getOrNull()
        }
        if (known.isEmpty()) return
        known.forEach { (_, url) -> audioCache.pin(url) }
        queue.restoreDone(known.map { (record, _) -> record.trackId })
        publish()
        scope.launch(Dispatchers.IO) {
            val missing = known.filterNot { (_, url) ->
                runCatching { audioCache.isFullyCached(url) }.getOrDefault(false)
            }
            if (missing.isEmpty()) return@launch
            val missingIds = missing.map { (record, _) -> record.trackId }.toSet()
            mutex.withLock {
                val updated = store.read().filterNot { it.trackId in missingIds }
                store.write(updated)
                _records.value = updated
                missing.forEach { (_, url) -> audioCache.unpin(url) }
                queue.forgetDone(missingIds)
                publish()
            }
        }
    }

    /**
     * Сверить сохранённые записи с кешем ещё раз: после входа в приложение,
     * когда на старте процесса адреса сервера не было и записи не проверялись.
     */
    fun revalidate() {
        scope.launch { restoreCompleted() }
        scope.launch(Dispatchers.IO) { enrichMetadata() }
    }

    fun enqueue(track: Track) {
        val item = toItem(track) ?: return
        scope.launch {
            mutex.withLock { queue.enqueue(item); publish() }
            startWorker()
        }
    }

    fun enqueueAll(tracks: List<Track>, batchId: String) {
        val items = tracks.mapNotNull(::toItem)
        scope.launch {
            mutex.withLock { queue.enqueueAll(items, batchId); publish() }
            startWorker()
        }
    }

    fun cancel(trackId: Long) {
        scope.launch {
            val needsIoCancel = mutex.withLock { val result = queue.cancel(trackId); publish(); result }
            if (needsIoCancel) activeWriter?.cancel()
        }
    }

    fun cancelBatch(batchId: String) {
        scope.launch {
            val needsIoCancel = mutex.withLock { val result = queue.cancelBatch(batchId); publish(); result }
            if (needsIoCancel) activeWriter?.cancel()
        }
    }

    fun cancelAll() {
        scope.launch {
            val needsIoCancel = mutex.withLock { val result = queue.cancelAll(); publish(); result }
            if (needsIoCancel) activeWriter?.cancel()
        }
    }

    /** Кеш музыки очищен в настройках: состояния загрузок устарели. */
    fun onCacheCleared() = resetState()

    /** Адрес сервера сменился: отметки загрузок привязаны к URL старого сервера. */
    fun onConnectionChanged() = resetState()

    private fun resetState() {
        scope.launch {
            val needsIoCancel = mutex.withLock {
                val result = queue.cancelAll()
                queue.reset()
                store.clear()
                _records.value = emptyList()
                audioCache.unpinAll()
                publish()
                result
            }
            if (needsIoCancel) activeWriter?.cancel()
        }
    }

    /** Сохранить завершённую загрузку и закрепить её в кеше от вытеснения; под мьютексом. */
    private fun remember(item: DownloadItem) {
        val track = item.track
        val record = DownloadRecord(track.key, track.streamPath,
            track.title, track.artist, track.album, track.duration)
        val updated = store.read().filterNot { it.trackId == record.trackId } + record
        store.write(updated)
        _records.value = updated
        audioCache.pin(item.url)
    }

    /**
     * Долечивает метаданные записей старой версии (без title): запрос
     * GET /api/tracks/{id} и запись обратно в хранилище. Трек, удалённый с
     * сервера (404), запись оставляет — файл может лежать в кеше и играть
     * офлайн. Любая другая ошибка (нет сети, 401) прерывает проход: повтор
     * будет при следующем запуске или входе.
     */
    private suspend fun enrichMetadata() {
        val missing = store.read().filter { it.title == null }
        if (missing.isEmpty()) return
        val fetched = mutableListOf<DownloadRecord>()
        for (record in missing) {
            val result = runCatching { api.trackDetails(record.trackId) }
            val error = result.exceptionOrNull()
            if (error != null) {
                if (error is ApiException && error.code == 404) continue
                break
            }
            val track = result.getOrThrow()
            fetched += record.copy(title = track.title, artist = track.artist,
                album = track.album, duration = track.duration)
        }
        if (fetched.isEmpty()) return
        mutex.withLock {
            val byId = fetched.associateBy { it.trackId }
            val updated = store.read().map { byId[it.trackId] ?: it }
            store.write(updated)
            _records.value = updated
        }
    }

    private fun toItem(track: Track): DownloadItem? {
        if (!track.ready || track.key <= 0) return null
        val url = runCatching { api.url(track.streamPath) }.getOrNull()
        if (url == null) {
            AppLog.w("Downloads", "track ${track.key} has no usable stream URL")
            return null
        }
        return DownloadItem(track, url)
    }

    private fun publish() {
        _state.value = queue.snapshot()
    }

    private fun startWorker() {
        if (worker?.isActive == true) return
        worker = scope.launch {
            while (true) {
                val item = mutex.withLock { queue.next() }
                if (item == null) break
                download(item)
            }
        }
    }

    private suspend fun download(item: DownloadItem) {
        val id = item.track.key
        val url = item.url
        // Отмена могла прийти между next() и стартом загрузки.
        if (mutex.withLock { val skip = queue.takeIfCanceled(id); if (skip) publish(); skip }) return
        if (audioCache.isFullyCached(url)) {
            mutex.withLock { queue.complete(item, failed = false); remember(item); publish() }
            return
        }
        val writer = CacheWriter(downloadSource, DataSpec(Uri.parse(url), 0L, C.LENGTH_UNSET.toLong()), null,
            ProgressListenerFor(id))
        val canceledEarly = mutex.withLock {
            activeWriter = writer
            queue.isCancelRequested(id).also { if (it) publish() }
        }
        if (canceledEarly) writer.cancel()
        try {
            withContext(Dispatchers.IO) { writer.cache() }
            mutex.withLock {
                activeWriter = null
                queue.complete(item, failed = false)
                queue.clearProgress()
                remember(item)
                publish()
            }
            runCatching { audioCache.trimTo(settings.cache.value.limitBytes) }
        } catch (e: CancellationException) {
            mutex.withLock {
                activeWriter = null
                queue.clearProgress()
                publish()
            }
            throw e
        } catch (e: Exception) {
            val consumedByCancel = mutex.withLock {
                activeWriter = null
                queue.clearProgress()
                val result = queue.complete(item, failed = true)
                publish()
                result
            }
            if (!consumedByCancel) AppLog.e("Downloads", "track $id download failed", e)
        }
    }

    /** Прогресс приходит из IO-потока на каждый буфер; показываем его не чаще раза в 250 мс. */
    private inner class ProgressListenerFor(private val trackId: Long) : CacheWriter.ProgressListener {
        override fun onProgress(length: Long, bytesCached: Long, delta: Long) {
            val now = SystemClock.elapsedRealtime()
            if (now - lastProgressEmit < PROGRESS_EMIT_INTERVAL_MS) return
            lastProgressEmit = now
            scope.launch {
                mutex.withLock {
                    if (queue.activeTrackId != trackId) return@withLock
                    queue.setProgress(trackId, bytesCached, length)
                    publish()
                }
            }
        }
    }

    private companion object {
        const val PROGRESS_EMIT_INTERVAL_MS = 250L
    }
}
