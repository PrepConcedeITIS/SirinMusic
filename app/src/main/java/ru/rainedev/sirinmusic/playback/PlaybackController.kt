package ru.rainedev.sirinmusic.playback

import ru.rainedev.sirinmusic.R
import ru.rainedev.sirinmusic.strings
import android.content.Context
import android.content.Intent
import android.content.BroadcastReceiver
import android.content.IntentFilter
import android.media.AudioManager
import androidx.core.content.ContextCompat
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.MediaMetadata
import androidx.media3.common.Player
import androidx.media3.common.PlaybackException
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.DataSpec
import androidx.media3.datasource.cache.CacheDataSource
import androidx.media3.datasource.cache.CacheWriter
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withTimeoutOrNull
import ru.rainedev.sirinmusic.AppLog
import ru.rainedev.sirinmusic.SirinApp
import ru.rainedev.sirinmusic.data.ApiException
import ru.rainedev.sirinmusic.data.PlaybackState
import ru.rainedev.sirinmusic.data.MusikApi
import ru.rainedev.sirinmusic.data.Playlist
import ru.rainedev.sirinmusic.data.ServerConnection
import ru.rainedev.sirinmusic.data.Settings
import ru.rainedev.sirinmusic.data.Track


/**
 * Мозг воспроизведения. Очередь не строится на клиенте: ответ /api/events
 * содержит next — сервер сам решает, что играть дальше, и так работает обучение
 * вкуса. Клиент обязан честно присылать track_start / track_end / skip.
 */
@androidx.annotation.OptIn(markerClass = [androidx.media3.common.util.UnstableApi::class])
class PlaybackController(
    private val context: Context,
    private val api: MusikApi,
    private val settings: Settings,
) {

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val _ui = MutableStateFlow(PlayerUi())
    val ui: StateFlow<PlayerUi> = _ui.asStateFlow()

    /**
     * Прогресс воспроизведения — отдельный поток: тикер обновляет его каждые
     * 500 мс, и если бы positionSec жил в PlayerUi, каждое тик-значение порождало
     * бы пересборку всего дерева экранов (списки, навигация) — скролл дёргался.
     * Читают его только мини-плеер, «сейчас играет» и текст песни.
     */
    private val _progress = MutableStateFlow(PlaybackProgress())
    val progress: StateFlow<PlaybackProgress> = _progress.asStateFlow()

    private val audioCache = (context.applicationContext as SirinApp).audioCache

    /** Поток идёт через кеш, когда кеширование включено; иначе — напрямую с сервера. */
    @androidx.annotation.OptIn(markerClass = [androidx.media3.common.util.UnstableApi::class])
    private val streamFactory = DataSource.Factory {
        val upstream = AuthenticatedDataSourceFactory(api).createDataSource()
        if (settings.cache.value.cacheMusic) {
            CacheDataSource(audioCache.cache, upstream, CacheDataSource.FLAG_IGNORE_CACHE_ON_ERROR)
        } else upstream
    }

    private var loadJob: Job? = null
    private var prefetchJob: Job? = null
    private val PREFETCH_TRACKS = 3
    private val OFFLINE_SYNC_INTERVAL_MS = 5_000L
    private val MAX_HISTORY = 50
    private val MAX_PENDING_ACTIONS = 200
    private var generation = 0

    /** Отдельный источник только для префетча: CacheWriter требует конкретный CacheDataSource. */
    @androidx.annotation.OptIn(markerClass = [androidx.media3.common.util.UnstableApi::class])
    private val prefetchSource = CacheDataSource(
        audioCache.cache, AuthenticatedDataSourceFactory(api).createDataSource(), CacheDataSource.FLAG_IGNORE_CACHE_ON_ERROR)
    private val startGate = PlaybackStartGate()
    private var ticker: Job? = null
    private var listenedSec = 0.0
    private var startedReported = false
    private var ownsPlayback = false
    private var sessionConnection = settings.snapshot()
    private var syncUnavailable = false
    private var syncTicker: Job? = null
    private var syncJob: Job? = null
    private var syncError: String? = null
    private val syncMutex = Mutex()
    private val pendingClose = PendingPlaybackClose()
    private val failures = PlaybackFailures()
    private val snapshotStore = PlaybackSnapshotStore(context)
    private val pendingActions = mutableListOf<PendingPlaybackAction>()
    private val playedHistory = mutableListOf<Track>()
    private var networkOffline = false
    private var needsRemoteClaim = false
    private var reconnectJob: Job? = null

    private enum class SyncOutcome { OK, OFFLINE, STOPPED, FAILED, CANCELLED }

    private val restorer = PlaybackRestorer(scope,
        readState = { api.playbackState().state },
        readSession = api::now,
        canRestore = { !player.playWhenReady && !_ui.value.busy && !syncUnavailable },
        onRestore = { restored ->
            val (saved, now, track) = restored
            val item = mediaItem(track)
            generation++ // Old pause saves/events must not overwrite the restored session.
            pendingActions.clear()
            playedHistory.clear()
            networkOffline = false
            needsRemoteClaim = false
            reconnectJob?.cancel()
            reconnectJob = null
            _ui.update { it.copy(sessionId = now.sessionId, queue = if (now.fixed) now.tracks else now.queue,
                fixed = now.fixed, mode = now.mode.orEmpty(), maturity = now.maturity,
                anchor = if (now.fixed || now.mode != "radio") null else now.anchor,
                stationName = now.name) }
            installTrack(track, safePlaybackPosition(saved.positionSec, track.duration ?: 0.0), saved.listenedSec, resumed = true, item = item)
        },
        onUnavailable = { syncUnavailable = true },
        onError = { error ->
            if (PlaybackRetry.isTransient(error)) {
                markOffline()
                // Offline startup keeps the local player usable with the last cached queue.
                if (_ui.value.current == null) restoreLocalPlayback()
            } else if (error is ApiException && error.code != 404) {
                _ui.update { it.copy(error = strings(R.string.playback_controller_7)) }
            }
        },
    )

    private val noisyReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            if (intent?.action == AudioManager.ACTION_AUDIO_BECOMING_NOISY) setPlaying(false)
        }
    }

    init {
        ContextCompat.registerReceiver(context.applicationContext, noisyReceiver,
            IntentFilter(AudioManager.ACTION_AUDIO_BECOMING_NOISY), ContextCompat.RECEIVER_NOT_EXPORTED)
    }

    val player: ExoPlayer by lazy { buildPlayer() }
    val sessionPlayer: SessionPlayer by lazy { SessionPlayer(this) }

    private fun buildPlayer(): ExoPlayer {
        // Bearer нужен и потоку: без него /api/stream отвечает 401.
        return ExoPlayer.Builder(context)
            .setMediaSourceFactory(DefaultMediaSourceFactory(streamFactory))
            .setAudioAttributes(AudioAttributes.Builder().setUsage(C.USAGE_MEDIA)
                .setContentType(C.AUDIO_CONTENT_TYPE_MUSIC).build(), /* handleAudioFocus = */ true)
            .setHandleAudioBecomingNoisy(true)
            // Hold CPU and Wi-Fi locks while playing so screen-off/Doze does not stall the stream.
            .setWakeMode(C.WAKE_MODE_NETWORK)
            .build()
            .also { it.addListener(PlayerEvents()) }
    }

    private inner class PlayerEvents : Player.Listener {
        override fun onPlayWhenReadyChanged(playWhenReady: Boolean, reason: Int) {
            if (!playWhenReady && reason == Player.PLAY_WHEN_READY_CHANGE_REASON_AUDIO_BECOMING_NOISY) {
                startGate.pause()
            }
        }
        override fun onPlayerError(error: PlaybackException) {
            AppLog.e("Playback", "player error ${error.errorCodeName}", error)
            if (_ui.value.busy) {
                _ui.update { it.copy(error = strings(R.string.playback_controller_1, error.errorCodeName)) }
                return // A pending source change or close request owns the transition.
            }
            _ui.update { it.copy(error = strings(R.string.playback_controller_1, error.errorCodeName), busy = false) }
            val current = _ui.value.current ?: return
            if (player.currentMediaItem?.mediaId != current.key.toString()) return
            val mediaFailure = error.errorCode in setOf(
                PlaybackException.ERROR_CODE_DECODER_INIT_FAILED,
                PlaybackException.ERROR_CODE_DECODER_QUERY_FAILED,
                PlaybackException.ERROR_CODE_DECODING_FAILED,
                PlaybackException.ERROR_CODE_DECODING_FORMAT_EXCEEDS_CAPABILITIES,
                PlaybackException.ERROR_CODE_DECODING_FORMAT_UNSUPPORTED,
                PlaybackException.ERROR_CODE_PARSING_CONTAINER_UNSUPPORTED,
                PlaybackException.ERROR_CODE_PARSING_CONTAINER_MALFORMED,
            )
            val playbackRequested = player.playWhenReady && startGate.allows(startGate.ticket)
            val transient = error.hasTransientCause()
            val action = failures.failed(mediaFailure, playbackRequested)
            if (transient && playbackRequested &&
                (action == PlaybackFailureAction.RETRY_SAME || action == PlaybackFailureAction.RETRY_COMPATIBLE ||
                    action == PlaybackFailureAction.SHOW_ERROR)) {
                val expected = generation
                val item = player.currentMediaItem
                val position = player.currentPosition.coerceAtLeast(0)
                val delayMs = if (action == PlaybackFailureAction.RETRY_SAME) failures.transientDelayMs() else 0L
                scope.launch {
                    val stillCurrent = {
                        generation == expected && player.playWhenReady && _ui.value.current?.key == current.key
                    }
                    if (networkOffline) {
                        if (stillCurrent()) reportAndAdvance("track_end", "unplayable")
                        return@launch
                    }
                    val reachable = action != PlaybackFailureAction.SHOW_ERROR || serverReachable()
                    if (!reachable) {
                        if (stillCurrent()) {
                            markOffline()
                            reportAndAdvance("track_end", "unplayable")
                        }
                        return@launch
                    }
                    if (action == PlaybackFailureAction.SHOW_ERROR) {
                        if (stillCurrent()) reportAndAdvance("track_end", "unplayable")
                        return@launch
                    }
                    if (delayMs > 0) delay(delayMs)
                    if (!stillCurrent()) return@launch
                    if (action == PlaybackFailureAction.RETRY_COMPATIBLE) {
                        val compatible = item?.buildUpon()?.setUri(api.compatibleStreamUrl(current))?.build()
                            ?: return@launch
                        // Keep this impression, position and listening time; do not emit another track_start.
                        player.setMediaItem(compatible, position)
                        player.prepare()
                        player.play()
                    } else {
                        player.setMediaItem(item ?: return@launch, position)
                        player.prepare()
                    }
                    _ui.update { it.copy(error = null) }
                }
                return
            }
            when (action) {
                PlaybackFailureAction.SHOW_ERROR -> Unit
                PlaybackFailureAction.RETRY_COMPATIBLE -> {
                    val position = player.currentPosition.coerceAtLeast(0)
                    val item = player.currentMediaItem?.buildUpon()?.setUri(api.compatibleStreamUrl(current))?.build() ?: return
                    // Keep this impression, position and listening time; do not emit another track_start.
                    player.setMediaItem(item, position)
                    player.prepare()
                    player.play()
                    _ui.update { it.copy(error = null) }
                }
                PlaybackFailureAction.RETRY_SAME -> {
                    // Переходящая сетевая ошибка (экран погаш, роуминг Wi-Fi, Doze,
                    // перезапуск сервера): переоткрыть тот же поток с текущей позиции
                    // с backoff, а не глушить воспроизведение в фоне.
                    val position = player.currentPosition.coerceAtLeast(0)
                    val item = player.currentMediaItem ?: return
                    val delayMs = failures.transientDelayMs()
                    val expected = generation
                    scope.launch {
                        delay(delayMs)
                        // Пользователь мог сменить трек или поставить на паузу за время backoff.
                        if (generation == expected && player.playWhenReady) {
                            player.setMediaItem(item, position)
                            player.prepare()
                            _ui.update { it.copy(error = null) }
                        }
                    }
                }
                PlaybackFailureAction.ADVANCE -> {
                    val expected = generation
                    scope.launch { if (generation == expected) reportAndAdvance("track_end", "unplayable") }
                }
                PlaybackFailureAction.STOP -> {
                    startGate.pause()
                    player.pause()
                    _ui.update { it.copy(error = strings(R.string.playback_controller_2)) }
                }
            }
        }

        override fun onIsPlayingChanged(isPlaying: Boolean) {
            _ui.update { it.copy(isPlaying = isPlaying) }
            if (isPlaying) {
                failures.playing(); startTicker(); startSyncTicker(); persistSnapshot()
            } else {
                ticker?.cancel(); syncTicker?.cancel()
                persistSnapshot()
                if (ownsPlayback && !networkOffline) syncOnce()
            }
        }

        override fun onPlaybackStateChanged(state: Int) {
            if (state == Player.STATE_ENDED) {
                val expected = generation
                scope.launch { if (generation == expected) reportAndAdvance("track_end") }
            }
        }
    }

    private fun startTicker() {
        ticker?.cancel()
        ticker = scope.launch {
            var cacheTicks = 0
            var snapshotTicks = 0
            while (true) {
                val pos = player.currentPosition.coerceAtLeast(0) / 1000.0
                val dur = player.duration.let { if (it == C.TIME_UNSET) 0L else it } / 1000.0
                if (player.isPlaying) listenedSec += 0.5
                _progress.update { it.copy(positionSec = pos, durationSec = dur) }
                if (++cacheTicks >= 60) {
                    cacheTicks = 0
                    val cacheSettings = settings.cache.value
                    if (cacheSettings.cacheMusic && cacheSettings.limitBytes > 0) {
                        scope.launch(Dispatchers.IO) {
                            runCatching { audioCache.trimTo(cacheSettings.limitBytes) }
                        }
                    }
                }
                if (++snapshotTicks >= 20) {
                    snapshotTicks = 0
                    persistSnapshot()
                }
                delay(500)
            }
        }
    }

    // ---- запуск источников ----

    fun startRadio(seed: Long? = null, artist: String? = null, album: String? = null) =
        load({ api.startRadio(seed, artist, album) })

    // Очередь закончилась (например, доиграл альбом): радио по альбому
    // закончившегося трека. Кулдаун не даёт маленькой библиотеке зациклиться
    // радио->ended->радио — как AUTO_RADIO_COOLDOWN_MS на вебе.
    private var lastQueueRadioAt = 0L

    private fun startQueueRadio(last: Track) {
        val now = System.currentTimeMillis()
        if (now - lastQueueRadioAt < 15_000) return
        lastQueueRadioAt = now
        val handoff = queueRadioHandoff(last)
        startRadio(seed = handoff.trackId, artist = handoff.artist, album = handoff.album)
    }

    /** «Ближе»/«шире»: перестроить текущую радио-сессию, сохранив якорь (веб tuneRadio). */
    fun tuneRadio(proximity: String) {
        val snapshot = _ui.value
        val session = snapshot.sessionId ?: return
        if (snapshot.anchor?.kind.isNullOrBlank()) return
        load({ api.startRadio(sessionId = session, proximity = proximity) })
    }

    fun playMix(kind: String, startTrack: Track? = null) {
        val track = startTrack
        // Подборка — серверная генерация; оффлайн играем только нажатый трек, если он скачан.
        if (track == null) load({ api.playMix(kind, null) })
        else load({ api.playMix(kind, track.key) }) { ticket -> startLocalTrack(track, ticket) }
    }

    fun playTrack(track: Track) {
        val resumeIndex = fixedResumeIndex(_ui.value, track.key)
        if (resumeIndex != null) jumpToIndex(resumeIndex)
        else load({ api.playTrack(track.key) }) { ticket -> startLocalTrack(track, ticket) }
    }
    /**
     * Сервер строит фиксированную очередь из всего избранного с нажатого трека,
     * поэтому оффлайн-запас берёт ту же очередь из переданного локального списка
     * избранного; без списка (или если трека в нём нет) играем один трек.
     */
    fun playFavorite(track: Track, favorites: List<Track> = emptyList()) {
        val index = favorites.indexOfFirst { it.key == track.key }
        if (index >= 0) {
            load({ api.playFavorite(track.key) }) { ticket -> startLocalQueue(favorites, index, ticket) }
        } else {
            load({ api.playFavorite(track.key) }) { ticket -> startLocalTrack(track, ticket) }
        }
    }

    /**
     * Фиксированная очередь из показанного списка с нажатого трека — как playFixed
     * с track_ids на вебе (страницы артиста/альбома).
     */
    fun playList(tracks: List<Track>, startIndex: Int, name: String) {
        val ids = tracks.map { it.key }.filter { it > 0 }
        val start = tracks.getOrNull(startIndex)?.key?.takeIf { it > 0 } ?: ids.firstOrNull() ?: return
        val fallbackIndex = tracks.indexOfFirst { it.key == start }
        load({ api.playList(ids, start, name) }) { ticket -> startLocalQueue(tracks, fallbackIndex, ticket) }
    }

    fun playArtist(artist: String, tracks: List<Track> = emptyList()) {
        load({ api.playArtist(artist) }) { ticket -> startLocalQueue(tracks, 0, ticket) }
    }

    fun playAlbum(artist: String, album: String, tracks: List<Track> = emptyList()) {
        load({ api.playAlbum(artist, album) }) { ticket -> startLocalQueue(tracks, 0, ticket) }
    }

    fun playPlaylist(playlist: Playlist, index: Int = 0) {
        // UI считает индекс только по разобранным трекам (track_id > 0) — локальная
        // очередь фильтруется так же, чтобы index указывал на тот же трек.
        val resolved = playlist.tracks.filter { it.trackId > 0 }.map { it.asTrack() }
        load({ api.playPlaylist(playlist.id, index) }) { ticket -> startLocalQueue(resolved, index, ticket) }
    }
    fun setContexts(session: String, ids: List<String>) { _ui.update { if (it.sessionId == session) it.copy(contextIds = ids) else it } }

    /**
     * Убрать элемент из очереди радио (свайп в плеере). Список приходит
     * ответом сервера; onResult получает текст ошибки или null при успехе.
     */
    fun removeFromQueue(index: Int, onResult: (String?) -> Unit) {
        val session = _ui.value.sessionId
        if (session == null) {
            onResult(strings(R.string.playback_controller_8))
            return
        }
        scope.launch {
            try {
                val reply = api.removeQueued(session, index)
                _ui.update { if (it.sessionId == session) it.copy(
                    queue = if (reply.fixed) reply.tracks else reply.queue,
                    fixed = reply.fixed,
                ) else it }
                onResult(null)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                onResult(e.message)
            }
        }
    }

    /**
     * Альбом в очередь текущей сессии («Следующим»/«В конец» на странице альбома).
     * Воспроизведение не прерывается; onResult получает текст ошибки или null при успехе.
     */
    fun enqueueAlbum(artist: String, album: String, position: String, onResult: (String?) -> Unit) {
        val session = _ui.value.sessionId
        if (session == null) {
            onResult(strings(R.string.playback_controller_8))
            return
        }
        scope.launch {
            try {
                val reply = api.enqueue(session, artist = artist, album = album, position = position)
                _ui.update { if (it.sessionId == session) it.copy(
                    queue = if (reply.fixed) reply.tracks else reply.queue,
                    fixed = reply.fixed,
                ) else it }
                onResult(null)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                onResult(e.message)
            }
        }
    }
    /**
     * Треки в очередь текущей сессии («Следующим»/«В конец» из меню трека на любой
     * странице со списком). Воспроизведение не прерывается; onResult получает текст
     * ошибки или null при успехе.
     */
    fun enqueueTracks(tracks: List<Track>, position: String, onResult: (String?) -> Unit) {
        val session = _ui.value.sessionId
        if (session == null) {
            onResult(strings(R.string.playback_controller_8))
            return
        }
        val ids = tracks.filter { it.ready }.map { it.key }.filter { it > 0 }
        if (ids.isEmpty()) {
            onResult(null)
            return
        }
        scope.launch {
            try {
                val reply = api.enqueue(session, position = position, trackIds = ids)
                _ui.update { if (it.sessionId == session) it.copy(
                    queue = if (reply.fixed) reply.tracks else reply.queue,
                    fixed = reply.fixed,
                ) else it }
                onResult(null)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                onResult(e.message)
            }
        }
    }

    fun setFavorites(ids: Set<Long>) { _ui.update { it.copy(favorites = ids) } }


    /**
     * Запуск воспроизведения с сервера. [offlineFallback] — что играть, если
     * сервер недоступен: при уже известном оффлайне запрос к серверу не
     * тратится, при переходящей ошибке устройство помечается оффлайн и
     * запускается запас (скачанный трек или локальная очередь).
     */
    private fun load(
        block: suspend () -> ru.rainedev.sirinmusic.data.RadioStart,
        offlineFallback: (suspend (startTicket: Long) -> Unit)? = null,
    ) {
        restorer.cancel()
        loadJob?.cancel()
        generation++
        val requestGeneration = generation
        val startTicket = startGate.requestPlay()
        loadJob = scope.launch {
            _ui.update { it.copy(busy = true, error = null) }
            if (offlineFallback != null && networkOffline) {
                offlineFallback(startTicket)
                return@launch
            }
            try {
                val reply = block()
                if (generation != requestGeneration) return@launch
                val current = reply.current?.takeIf { it.key > 0 && it.ready }
                if (current == null) {
                    _ui.update { it.copy(busy = false, error = strings(R.string.playback_controller_3)) }
                    return@launch
                }
                val item = mediaItem(current)
                playedHistory.clear()
                _ui.update { it.copy(
                    sessionId = reply.sessionId ?: it.sessionId,
                    contextIds = emptyList(),
                    queue = if (reply.fixed) reply.tracks else reply.queue,
                    fixed = reply.fixed,
                    ended = false,
                    ratings = emptyMap(),
                    ratingPending = emptySet(),
                    maturity = reply.maturity ?: it.maturity,
                    mode = reply.mode ?: it.mode,
                    // Якорь имеет смысл только в радио-режиме (как syncRadioChrome на вебе).
                    anchor = if (reply.fixed || (reply.mode ?: it.mode) != "radio") null else reply.anchor,
                    stationName = reply.name,
                    busy = false,
                ) }
                play(current, startTicket, item, recordHistory = false)
                prefetchQueue()
            } catch (e: CancellationException) { throw e }
            catch (e: Exception) {
                AppLog.e("Playback", "load failed", e)
                if (generation != requestGeneration) return@launch
                if (offlineFallback != null && PlaybackRetry.isTransient(e)) {
                    markOffline()
                    offlineFallback(startTicket)
                    return@launch
                }
                _ui.update { it.copy(busy = false, error = e.message) }
            }
        }
    }

    /** Оффлайн-запас точечного запуска: трек целиком лежит в кеше — играем его, иначе ошибка. */
    private suspend fun startLocalTrack(track: Track, startTicket: Long) {
        if (isOfflinePlayable(track)) {
            _ui.update { localFixedQueueUi(it, listOf(track)) }
            play(track, startTicket)
        } else {
            _ui.update { it.copy(busy = false, error = strings(R.string.playback_controller_9)) }
        }
    }

    /** Оффлайн-запас запуска списка: фиксированная очередь из показанных треков с нажатого. */
    private suspend fun startLocalQueue(tracks: List<Track>, startIndex: Int, startTicket: Long) {
        val start = tracks.getOrNull(startIndex)
        if (start != null && isOfflinePlayable(start)) {
            _ui.update { localFixedQueueUi(it, tracks) }
            play(start, startTicket)
        } else {
            _ui.update { it.copy(busy = false, error = strings(R.string.playback_controller_9)) }
        }
    }

    // ---- управление ----

    fun dismissError(message: String) {
        _ui.update { if (it.error == message) it.copy(error = null) else it }
    }

    fun togglePlay() = setPlaying(!player.playWhenReady)

    fun setPlaying(playing: Boolean) {
        restorer.cancel()
        if (!playing) {
            startGate.pause()
            if (_ui.value.current != null) {
                val wasPlaying = player.isPlaying
                player.pause()
                persistSnapshot()
                if (!wasPlaying && ownsPlayback && !networkOffline) syncOnce()
            }
            return
        }
        if (_ui.value.busy) return
        if (_ui.value.ended) {
            val snapshot = _ui.value
            if (snapshot.fixed && snapshot.sessionId != null) jumpToIndex(0)
            else snapshot.current?.let { playTrack(it) }
            return
        }
        if (_ui.value.current == null) return
        beginPlayback(generation, startGate.requestPlay())
    }

    fun seekTo(sec: Double) {
        restorer.cancel()
        val position = safePlaybackPosition(sec, _progress.value.durationSec)
        player.seekTo((position * 1000).toLong())
        _progress.update { it.copy(positionSec = position) }
        persistSnapshot()
        if (ownsPlayback && !networkOffline) syncOnce()
    }

    fun skip() = scope.launch { reportAndAdvance("skip") }

    fun previous() = scope.launch {
        val snapshot = _ui.value
        val session = snapshot.sessionId ?: return@launch
        if (snapshot.busy) return@launch
        restorer.cancel()
        val requestGeneration = generation
        // Navigation preserves play/pause intent, including a pause while /previous is pending.
        val startTicket = startGate.ticket
        _ui.update { it.copy(busy = true, error = null) }
        try {
            if (!networkOffline) {
                try {
                    val first = snapshot.fixed && snapshot.repeatAll && snapshot.queue.size > 1 &&
                        snapshot.queue.firstOrNull()?.key == snapshot.current?.key
                    val reply = if (first) api.jumpIndex(session, snapshot.queue.lastIndex) else api.previous(session)
                    if (requestGeneration == generation) {
                        val item = reply.current?.let(::mediaItem)
                        if (reply.current != null && !snapshot.fixed &&
                            playedHistory.lastOrNull()?.key == reply.current.key) {
                            playedHistory.removeAt(playedHistory.lastIndex)
                        }
                        _ui.update { it.copy(queue = if (reply.fixed) reply.tracks else reply.queue, fixed = reply.fixed) }
                        reply.current?.let { play(it, startTicket, requireNotNull(item), recordHistory = false) }
                    }
                    return@launch
                } catch (e: CancellationException) { throw e }
                catch (e: Exception) {
                    if (requestGeneration != generation) return@launch
                    if (!PlaybackRetry.isTransient(e)) throw e
                    markOffline()
                }
            }
            if (requestGeneration != generation) return@launch
            val current = _ui.value
            val step = OfflinePlayback.previous(current, playedHistory)
            if (step == null || !isOfflinePlayable(step.track)) {
                _ui.update { it.copy(error = strings(R.string.playback_controller_9), busy = false) }
                return@launch
            }
            val wrapToEnd = current.fixed && current.repeatAll && current.queue.size > 1 &&
                OfflinePlayback.isFixedFirst(current)
            val pending = if (wrapToEnd) {
                PendingPlaybackAction.jumpTrack(session, step.track.key)
            } else {
                PendingPlaybackAction.previous(session)
            }
            if (!current.fixed && playedHistory.lastOrNull()?.key == step.track.key) {
                playedHistory.removeAt(playedHistory.lastIndex)
            }
            queuePending(pending)
            _ui.update { it.copy(queue = step.ui.queue, ended = false, busy = false) }
            play(step.track, startTicket, recordHistory = false)
        } catch (e: CancellationException) { throw e }
        catch (e: Exception) { if (requestGeneration == generation) _ui.update { it.copy(error = e.message) } }
        finally { if (requestGeneration == generation) _ui.update { it.copy(busy = false) } }
    }

    fun like() { _ui.value.current?.let { rate(it.key, "like") } }
    fun dislike() { _ui.value.current?.let { rate(it.key, "dislike") } }

    /** Повтор трека использует ExoPlayer; повтор списка возвращает серверную сессию к началу. */
    fun toggleRepeat() {
        val snapshot = _ui.value
        val one = !snapshot.repeatOne && !snapshot.repeatAll
        val all = snapshot.repeatOne && snapshot.fixed
        player.repeatMode = if (one) Player.REPEAT_MODE_ONE else Player.REPEAT_MODE_OFF
        _ui.update { it.copy(repeatOne = one, repeatAll = all) }
        persistSnapshot()
    }

    fun rate(id: Long, type: String) {
        require(type == "like" || type == "dislike")
        val snapshot = _ui.value
        val session = snapshot.sessionId ?: return
        if (id in snapshot.ratingPending || snapshot.ratings[id] == type) return
        restorer.cancel()
        val current = snapshot.current?.takeIf { it.key == id }
        val requestGeneration = generation
        _ui.update { it.copy(ratingPending = it.ratingPending + id) }
        scope.launch {
            try {
                val progress = _progress.value
                val reply = api.event(type, id, session, current?.impressionId,
                    if (current != null) progress.positionSec else 0.0,
                    if (current != null) progress.durationSec else 0.0,
                    if (current != null) listenedSec else 0.0)
                if (generation == requestGeneration) {
                    applyQueue(reply)
                    _ui.update { it.copy(ratings = it.ratings + (id to (reply.rating ?: type))) }
                }
            } catch (e: CancellationException) { throw e }
            catch (e: Exception) { if (generation == requestGeneration) _ui.update { it.copy(error = e.message) } }
            finally { if (generation == requestGeneration) _ui.update { it.copy(ratingPending = it.ratingPending - id) } }
        }
    }

    fun jumpTo(trackId: Long) = jump(trackId = trackId)
    fun jumpToIndex(index: Int) = jump(index = index)
    private fun jump(trackId: Long? = null, index: Int? = null) {
        val snapshot = _ui.value
        val session = snapshot.sessionId ?: return
        if (snapshot.busy) return
        restorer.cancel()
        val requestGeneration = generation
        val startTicket = startGate.requestPlay()
        _ui.update { it.copy(busy = true, error = null) }
        scope.launch {
            try {
                if (!networkOffline) {
                    try {
                        val reply = if (index != null) api.jumpIndex(session, index) else api.jump(session, requireNotNull(trackId))
                        if (requestGeneration == generation) {
                            val item = reply.current?.let(::mediaItem)
                            _ui.update { it.copy(queue = if (reply.fixed) reply.tracks else reply.queue, fixed = reply.fixed) }
                            reply.current?.let { play(it, startTicket, requireNotNull(item)) }
                        }
                        return@launch
                    } catch (e: CancellationException) { throw e }
                    catch (e: Exception) {
                        if (requestGeneration != generation) return@launch
                        if (!PlaybackRetry.isTransient(e)) throw e
                        markOffline()
                    }
                }
                if (requestGeneration != generation) return@launch
                val current = _ui.value
                val step = OfflinePlayback.jump(current, trackId, index)
                if (step == null || !isOfflinePlayable(step.track)) {
                    _ui.update { it.copy(error = strings(R.string.playback_controller_9), busy = false) }
                    return@launch
                }
                val pending = PendingPlaybackAction.jumpTrack(session, step.track.key)
                queuePending(pending)
                _ui.update { it.copy(queue = step.ui.queue, ended = false, busy = false) }
                play(step.track, startTicket)
            } catch (e: CancellationException) { throw e }
            catch (e: Exception) { if (requestGeneration == generation) _ui.update { it.copy(error = e.message) } }
            finally { if (requestGeneration == generation) _ui.update { it.copy(busy = false) } }
        }
    }

    private fun sendSimple(type: String) {
        val snapshot = _ui.value
        val cur = snapshot.current ?: return
        val pendingStart = PendingPlaybackAction.start(snapshot.sessionId, cur)
        if (networkOffline) {
            queuePending(pendingStart)
            return
        }
        val requestGeneration = generation
        scope.launch {
            try {
                val progress = _progress.value
                val reply = api.event(
                    type = type,
                    trackId = cur.key,
                    sessionId = snapshot.sessionId,
                    impressionId = cur.impressionId,
                    positionSec = progress.positionSec,
                    durationSec = progress.durationSec,
                    listenedSec = listenedSec,
                    eventId = requireNotNull(pendingStart.eventId),
                )
                if (generation == requestGeneration) applyQueue(reply)
            } catch (e: CancellationException) { throw e }
            catch (e: Exception) {
                if (generation != requestGeneration) return@launch
                if (PlaybackRetry.isTransient(e)) {
                    markOffline()
                    // Reuse the same event id: a lost response may already have recorded this start.
                    queuePending(pendingStart)
                } else {
                    _ui.update { it.copy(error = e.message) }
                }
            }
        }
    }

    /** Only skip/end advance a session; ratings leave the current track in place. */
    private suspend fun reportAndAdvance(type: String, reason: String = if (type == "skip") "skipped" else "completed") {
        val snapshot = _ui.value
        val cur = snapshot.current ?: return
        if (snapshot.busy) return
        restorer.cancel()
        val requestGeneration = generation
        val startTicket = startGate.ticket
        _ui.update { it.copy(busy = true, error = null) }
        try {
            val progress = _progress.value
            val event = pendingClose.event(type, snapshot.sessionId, cur, progress.positionSec,
                progress.durationSec, listenedSec, reason)
            var online = !networkOffline
            if (online) {
                // saveRemoteState retries transient network failures with backoff, so a
                // track boundary hiccup does not stall the queue.
                val outcome = saveRemoteState(!ownsPlayback, requestGeneration,
                    canContinue = { requestGeneration == generation })
                if (requestGeneration != generation) return
                when (outcome) {
                    SyncOutcome.CANCELLED, SyncOutcome.FAILED, SyncOutcome.STOPPED -> return
                    SyncOutcome.OFFLINE -> online = false
                    SyncOutcome.OK -> ownsPlayback = true
                }
            }
            if (online) {
                val reply = try {
                    // The close event is idempotent (fixed eventId), so retrying cannot double-count.
                    api.event(event.type, event.trackId, event.sessionId, event.impressionId,
                        event.position, event.duration, event.listened, eventId = event.id, reason = event.reason)
                } catch (e: CancellationException) { throw e }
                catch (e: Exception) {
                    if (requestGeneration != generation) return
                    if (!PlaybackRetry.isTransient(e)) throw e
                    markOffline()
                    online = false
                    null
                }
                if (online && reply != null) {
                    if (requestGeneration != generation) return
                    val action = advanceAction(reply, snapshot.fixed, cur)
                    val nextItem = if (action == AdvanceAction.PLAY_NEXT) mediaItem(requireNotNull(reply.next)) else null
                    applyQueue(reply)
                    when (action) {
                        AdvanceAction.PLAY_NEXT -> play(requireNotNull(reply.next), startTicket, requireNotNull(nextItem))
                        AdvanceAction.STOP -> {
                            if (snapshot.fixed && snapshot.repeatAll && snapshot.sessionId != null) {
                                val restart = try {
                                    api.jumpIndex(snapshot.sessionId, 0)
                                } catch (e: CancellationException) { throw e }
                                catch (e: Exception) {
                                    if (requestGeneration != generation) return
                                    if (!PlaybackRetry.isTransient(e)) throw e
                                    markOffline()
                                    val step = OfflinePlayback.jump(snapshot, null, 0)
                                    if (step != null && isOfflinePlayable(step.track)) {
                                        queuePending(PendingPlaybackAction.jumpIndex(snapshot.sessionId, 0))
                                        _ui.update { it.copy(queue = step.ui.queue, ended = false, busy = false) }
                                        play(step.track, startTicket)
                                    } else {
                                        _ui.update { it.copy(error = strings(R.string.playback_controller_10), busy = false) }
                                    }
                                    return
                                }
                                if (requestGeneration != generation) return
                                val first = restart.current ?: error("Empty fixed list")
                                val firstItem = mediaItem(first)
                                _ui.update { it.copy(queue = restart.tracks, fixed = restart.fixed) }
                                play(first, startTicket, firstItem)
                                prefetchQueue()
                            } else if (reply.ended && startGate.allows(startTicket)) {
                                // Queue finished: pass playback to radio like the web client.
                                player.pause()
                                _ui.update { it.copy(ended = true) }
                                startQueueRadio(cur)
                            } else {
                                player.pause()
                                _ui.update { it.copy(ended = true) }
                                persistSnapshot()
                            }
                        }
                        AdvanceAction.START_RADIO -> if (startGate.allows(startTicket)) startRadio()
                        AdvanceAction.KEEP_CURRENT -> Unit // Duplicate close: never seek/restart the same impression.
                    }
                    return
                }
            }
            if (requestGeneration != generation) return
            localAdvance(snapshot, cur, type, event, requestGeneration, startTicket)
        } catch (e: CancellationException) { throw e }
        catch (e: Exception) {
            AppLog.e("Playback", "advance failed", e)
            if (requestGeneration == generation) _ui.update { it.copy(error = e.message) }
        }
        finally { if (requestGeneration == generation) _ui.update { it.copy(busy = false) } }
    }

    /**
     * Continue from the queue already known to the client using only fully cached
     * tracks, and remember the closes/jumps to replay when the server returns.
     */
    private suspend fun localAdvance(
        snapshot: PlayerUi,
        cur: Track,
        type: String,
        closeEvent: PlaybackCloseEvent,
        requestGeneration: Int,
        startTicket: Long,
    ) {
        if (requestGeneration != generation) return
        val candidates = OfflinePlayback.nextCandidates(snapshot)
        var selected: OfflineStep? = null
        var skipped = 0
        for ((i, candidate) in candidates.withIndex()) {
            if (requestGeneration != generation) return
            if (isOfflinePlayable(candidate.track)) {
                selected = candidate
                skipped = i
                break
            }
        }
        if (selected == null) {
            if (type == "skip" && candidates.isNotEmpty()) {
                // Skip failed because the next track is not cached; keep the current track.
                _ui.update { it.copy(error = strings(R.string.playback_controller_10), busy = false) }
                return
            }
            queuePending(PendingPlaybackAction.close(closeEvent))
            player.pause()
            val naturalEnd = snapshot.fixed && !snapshot.repeatAll && candidates.isEmpty()
            _ui.update {
                it.copy(
                    ended = true,
                    busy = false,
                    error = if (naturalEnd) null else strings(R.string.playback_controller_10),
                )
            }
            persistSnapshot()
            return
        }
        queuePending(PendingPlaybackAction.close(closeEvent))
        val fixedIndex = if (snapshot.fixed) OfflinePlayback.fixedIndex(snapshot) else null
        val wrapped = snapshot.fixed && fixedIndex != null && selected.queueIndex != null &&
            selected.queueIndex <= fixedIndex
        if (skipped > 0 || wrapped) {
            // The server's next track after this close is not the locally selected one.
            queuePending(PendingPlaybackAction.jumpTrack(snapshot.sessionId, selected.track.key))
        }
        _ui.update { it.copy(queue = selected.ui.queue, ended = false, error = null, busy = false) }
        play(selected.track, startTicket)
    }

    private suspend fun isOfflinePlayable(track: Track): Boolean {
        if (!track.ready || track.key <= 0) return false
        return try {
            settings.cache.value.cacheMusic && audioCache.isFullyCached(api.url(track.streamPath))
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            false
        }
    }

    private fun applyQueue(reply: ru.rainedev.sirinmusic.data.EventReply) {
        _ui.update {
            it.copy(
                sessionId = reply.sessionId ?: it.sessionId,
                queue = if (reply.fixed || it.fixed) reply.tracks ?: it.queue else reply.queue,
                maturity = reply.maturity ?: it.maturity,
            )
        }
        prefetchQueue()
        persistSnapshot()
    }

    /** Upcoming tracks are downloaded ahead so a network drop does not stop playback at a boundary. */
    private fun prefetchQueue() {
        prefetchJob?.cancel()
        val cache = settings.cache.value
        if (!cache.cacheMusic || !cache.prefetchQueue) return
        val urls = OfflinePlayback.upcoming(_ui.value, PREFETCH_TRACKS)
            .filter { it.ready && it.key > 0 }
            .map { api.url(it.streamPath) }
            .distinct()
        if (urls.isEmpty()) return
        prefetchJob = scope.launch(Dispatchers.IO) {
            val whole = C.LENGTH_UNSET.toLong()
            for (url in urls) {
                if (!isActive) break
                if (audioCache.isFullyCached(url)) continue
                runCatching {
                    CacheWriter(prefetchSource, DataSpec(android.net.Uri.parse(url), 0L, whole), null, null).cache()
                    audioCache.trimTo(cache.limitBytes)
                }
            }
        }
    }

    private fun play(
        track: Track,
        startTicket: Long,
        item: MediaItem = mediaItem(track),
        recordHistory: Boolean = true,
    ) {
        if (recordHistory) recordHistoryBefore(track)
        generation++
        installTrack(track, 0.0, 0.0, resumed = false, item = item)
        if (startGate.allows(startTicket)) beginPlayback(generation, startTicket)
    }

    private fun recordHistoryBefore(track: Track) {
        val previous = _ui.value.current ?: return
        if (previous.key == track.key) return
        playedHistory += previous
        if (playedHistory.size > MAX_HISTORY) playedHistory.removeAt(0)
    }

    private fun mediaItem(track: Track): MediaItem {
        require(track.key > 0 && track.ready) { strings(R.string.playback_controller_3) }
        // Метаданные нужны не для UI, а для экрана блокировки и шторки.
        val metadata = MediaMetadata.Builder()
            .setTitle(track.title.orEmpty())
            .setArtist(track.artist.orEmpty())
            .setAlbumTitle(track.album.orEmpty())
            .setArtworkUri(android.net.Uri.parse(api.url(track.artworkPath)))
            .build()
        return MediaItem.Builder()
            .setUri(api.url(track.streamPath))
            .setMediaId(track.key.toString())
            .setMediaMetadata(metadata)
            .build()
    }

    private fun installTrack(track: Track, position: Double, listened: Double, resumed: Boolean, item: MediaItem = mediaItem(track)) {
        AppLog.i("Playback", "install track=${track.key} position=${"%.1f".format(position)} resumed=$resumed")
        sessionConnection = settings.snapshot()
        pendingClose.clear()
        failures.newTrack()
        ownsPlayback = false
        syncTicker?.cancel()
        syncJob?.cancel()
        syncError = null
        listenedSec = listened.takeIf { it.isFinite() && it >= 0.0 } ?: 0.0
        startedReported = resumed
        _ui.update { it.copy(current = track, ended = false, busy = false) }
        _progress.update { PlaybackProgress(positionSec = position, durationSec = track.duration ?: 0.0) }

        player.playWhenReady = false
        player.setMediaItem(item, (position * 1000).toLong())
        player.prepare()
        prefetchQueue()
        persistSnapshot()
    }

    private fun beginPlayback(expectedGeneration: Int, startTicket: Long) {
        _ui.update { it.copy(busy = true, error = null) }
        scope.launch {
            try {
                if (!startGate.allows(startTicket)) return@launch
                if (networkOffline) {
                    // Never wait on the reconnect retry chain: start the cached stream now.
                    if (generation != expectedGeneration) return@launch
                    ownsPlayback = true
                    needsRemoteClaim = true
                    scheduleReconnect()
                    startLocalPlayback()
                    return@launch
                }
                val outcome = saveRemoteState(true, expectedGeneration, playing = true,
                    canContinue = { startGate.allows(startTicket) })
                if (outcome == SyncOutcome.OK && generation == expectedGeneration && !startGate.allows(startTicket)) {
                    // A disconnect/pause arrived while the claim was in flight.
                    saveRemoteState(false, expectedGeneration, playing = false)
                    return@launch
                }
                if (generation != expectedGeneration || !startGate.allows(startTicket)) return@launch
                when (outcome) {
                    SyncOutcome.OK -> {
                        ownsPlayback = true
                        needsRemoteClaim = false
                        startLocalPlayback()
                    }
                    SyncOutcome.OFFLINE -> {
                        // Play from the queue cache now; replay the claim/start on reconnect.
                        ownsPlayback = true
                        needsRemoteClaim = true
                        markOffline()
                        startLocalPlayback()
                    }
                    SyncOutcome.STOPPED, SyncOutcome.FAILED, SyncOutcome.CANCELLED -> Unit
                }
            } finally { if (generation == expectedGeneration) _ui.update { it.copy(busy = false) } }
        }
    }

    private fun startLocalPlayback() {
        AppLog.i("Playback", "begin playback gen=$generation offline=$networkOffline")
        // An error leaves ExoPlayer idle. An explicit Play must prepare it again.
        if (player.playbackState == Player.STATE_IDLE) player.prepare()
        player.play()
        startPlaybackService()
        if (!startedReported) {
            startedReported = true
            sendSimple("track_start")
        }
    }

    private fun startSyncTicker() {
        syncTicker?.cancel()
        syncTicker = scope.launch {
            while (player.isPlaying && ownsPlayback) {
                delay(5000)
                if (!player.isPlaying || !ownsPlayback) break
                if (networkOffline) continue
                val expected = generation
                if (saveRemoteState(false, expected) == SyncOutcome.STOPPED) break
            }
        }
    }

    private fun syncOnce() {
        val expected = generation
        // Coalesce bursts (pause + seek + buffering): only the latest position is worth sending.
        syncJob?.cancel()
        syncJob = scope.launch { if (ownsPlayback) saveRemoteState(false, expected) }
    }

    private fun showSyncError(message: String) {
        syncError = message
        _ui.update { it.copy(error = message) }
    }

    private fun clearSyncError() {
        val message = syncError ?: return
        syncError = null
        _ui.update { if (it.error == message) it.copy(error = null) else it }
    }

    private suspend fun saveRemoteState(
        claim: Boolean,
        expected: Int,
        playing: Boolean = player.isPlaying,
        canContinue: () -> Boolean = { true },
    ): SyncOutcome = syncMutex.withLock {
        saveRemoteStateLocked(claim, expected, playing, canContinue, force = false)
    }

    private suspend fun saveRemoteStateLocked(
        claim: Boolean,
        expected: Int,
        playing: Boolean,
        canContinue: () -> Boolean,
        force: Boolean,
    ): SyncOutcome {
        val stillWanted = { generation == expected && canContinue() }
        if (!stillWanted()) return SyncOutcome.CANCELLED
        val snapshot = _ui.value
        val current = snapshot.current ?: return SyncOutcome.CANCELLED
        if (syncUnavailable) return SyncOutcome.OK
        if (networkOffline && !force) return SyncOutcome.OFFLINE
        val state = PlaybackState(snapshot.sessionId.orEmpty(), current.key,
            safePlaybackPosition(player.currentPosition / 1000.0, _progress.value.durationSec),
            listenedSec, playing, settings.clientId)
        return try {
            val result = api.savePlaybackState(state, claim)
            if (generation != expected || !canContinue()) SyncOutcome.CANCELLED
            else if (!result.ok) {
                ownsPlayback = false
                networkOffline = false
                needsRemoteClaim = false
                generation++
                pendingActions.clear()
                snapshotStore.clear()
                player.pause()
                syncTicker?.cancel()
                _ui.update { it.copy(busy = false, error = strings(R.string.playback_controller_4)) }
                SyncOutcome.STOPPED
            } else {
                clearSyncError()
                SyncOutcome.OK
            }
        } catch (e: CancellationException) { throw e }
        catch (e: Exception) {
            when {
                generation != expected || !canContinue() -> SyncOutcome.CANCELLED
                e is ApiException && e.code == 404 -> { syncUnavailable = true; SyncOutcome.OK }
                PlaybackRetry.isTransient(e) -> {
                    AppLog.w("Playback", "state sync offline: ${e.javaClass.simpleName}")
                    markOffline()
                    SyncOutcome.OFFLINE
                }
                e is ApiException -> {
                    showSyncError(strings(R.string.playback_controller_5, e.message))
                    SyncOutcome.FAILED
                }
                else -> {
                    showSyncError(strings(R.string.playback_controller_6))
                    SyncOutcome.FAILED
                }
            }
        }
    }

    private fun markOffline() {
        networkOffline = true
        scheduleReconnect()
    }

    private fun scheduleReconnect() {
        if (reconnectJob?.isActive == true) return
        reconnectJob = scope.launch {
            while (isActive && networkOffline) {
                delay(OFFLINE_SYNC_INTERVAL_MS)
                if (!networkOffline) break
                attemptReconnect()
            }
        }
    }

    /** Probe the server and replay queued offline closes/jumps once it is reachable again. */
    private suspend fun attemptReconnect() {
        syncMutex.withLock {
            if (!networkOffline) return
            if (_ui.value.current == null) {
                networkOffline = false
                needsRemoteClaim = false
                return
            }
            val hadPending = pendingActions.isNotEmpty()
            var stateSaved = false
            if (hadPending || !_ui.value.ended) {
                val expected = generation
                if (!syncUnavailable) {
                    val outcome = saveRemoteStateLocked(
                        claim = needsRemoteClaim,
                        expected = expected,
                        playing = player.isPlaying,
                        canContinue = { generation == expected },
                        force = true,
                    )
                    if (outcome != SyncOutcome.OK || generation != expected) return
                }
                needsRemoteClaim = false
                stateSaved = true
            }
            if (hadPending) {
                if (!flushPendingActions()) return
                stateSaved = false // Close/jump/start replies may have moved the server session.
            }
            if (pendingActions.isNotEmpty()) return
            val expected = generation
            if (_ui.value.ended) {
                if (!stateSaved) {
                    if (!refreshEndedFromServer(expected)) return
                    if (generation != expected || pendingActions.isNotEmpty()) return
                }
            } else if (!stateSaved) {
                val outcome = saveRemoteStateLocked(
                    claim = false,
                    expected = expected,
                    playing = player.isPlaying,
                    canContinue = { generation == expected },
                    force = true,
                )
                if (outcome != SyncOutcome.OK || generation != expected) return
            }
            networkOffline = false
            needsRemoteClaim = false
            clearSyncError()
            persistSnapshot()
        }
    }

    /**
     * Local playback ended offline without a cached next track. After replaying the
     * close event the server session may point at the next (now streamable) track;
     * adopt it paused, without overwriting the server's authoritative pointer.
     */
    private suspend fun refreshEndedFromServer(expected: Int): Boolean {
        val snapshot = _ui.value
        val session = snapshot.sessionId ?: return true
        val now = try {
            api.now(session)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            return !PlaybackRetry.isTransient(e)
        }
        if (generation != expected || !_ui.value.ended || player.playWhenReady || pendingActions.isNotEmpty()) return true
        if (now.sessionId != null && now.sessionId != session) return true
        val track = now.current?.takeIf { it.key > 0 && it.ready } ?: return true
        if (track.key == snapshot.current?.key) return true
        val item = mediaItem(track)
        snapshot.current?.let { previous ->
            if (previous.key != track.key) {
                playedHistory += previous
                while (playedHistory.size > MAX_HISTORY) playedHistory.removeAt(0)
            }
        }
        generation++
        _ui.update {
            it.copy(
                sessionId = now.sessionId ?: it.sessionId,
                queue = if (now.fixed) now.tracks else now.queue,
                fixed = now.fixed,
                mode = now.mode ?: it.mode,
                maturity = now.maturity ?: it.maturity,
                anchor = if (now.fixed || (now.mode ?: it.mode) != "radio") null else now.anchor,
                stationName = now.name ?: it.stationName,
                ended = false,
                error = null,
                busy = false,
            )
        }
        installTrack(track, 0.0, 0.0, resumed = false, item = item)
        return true
    }

    private suspend fun flushPendingActions(): Boolean {
        while (true) {
            val action = pendingActions.firstOrNull() ?: return true
            try {
                when (action.kind) {
                    PendingPlaybackAction.CLOSE -> {
                        val ev = action.event ?: error("Missing close event")
                        api.event(ev.type, ev.trackId, ev.sessionId, ev.impressionId,
                            ev.position, ev.duration, ev.listened, eventId = ev.id, reason = ev.reason)
                    }
                    PendingPlaybackAction.START -> {
                        val track = action.track ?: error("Missing start track")
                        val eventId = action.eventId ?: error("Missing start event id")
                        api.event("track_start", track.key, action.sessionId, track.impressionId,
                            0.0, track.duration ?: 0.0, 0.0, eventId = eventId)
                    }
                    PendingPlaybackAction.JUMP_INDEX ->
                        api.jumpIndex(requireNotNull(action.sessionId), action.index)
                    PendingPlaybackAction.JUMP_TRACK ->
                        api.jump(requireNotNull(action.sessionId), action.trackId)
                    PendingPlaybackAction.PREVIOUS ->
                        api.previous(requireNotNull(action.sessionId))
                    else -> error("Unknown pending playback action ${action.kind}")
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                if (PlaybackRetry.isTransient(e)) return false
                AppLog.e("Playback", "dropping pending ${action.kind}", e)
            }
            // The list can be cleared by stop() while the request was in flight.
            if (pendingActions.isNotEmpty() && pendingActions.first() === action) pendingActions.removeAt(0)
            else pendingActions.remove(action)
            persistSnapshot()
        }
    }

    private fun queuePending(action: PendingPlaybackAction) {
        pendingActions += action
        while (pendingActions.size > MAX_PENDING_ACTIONS) pendingActions.removeAt(0)
        persistSnapshot()
    }

    private fun persistSnapshot() {
        val snapshot = _ui.value
        val current = snapshot.current ?: return
        snapshotStore.write(LocalPlaybackSnapshot(
            connectionKey = connectionKey(settings.snapshot()),
            sessionId = snapshot.sessionId,
            current = current,
            queue = snapshot.queue,
            fixed = snapshot.fixed,
            mode = snapshot.mode,
            maturity = snapshot.maturity,
            anchor = snapshot.anchor,
            stationName = snapshot.stationName,
            positionSec = _progress.value.positionSec,
            listenedSec = listenedSec,
            repeatOne = snapshot.repeatOne,
            repeatAll = snapshot.repeatAll,
            ended = snapshot.ended,
            history = playedHistory.takeLast(MAX_HISTORY),
            pendingActions = pendingActions.toList(),
        ))
    }

    private fun connectionKey(connection: ServerConnection): String =
        "${connection.baseUrl}#${connection.token.hashCode()}#${connection.clientId}"

    /** Startup with an unreachable server resumes the last local queue paused, without claiming playback. */
    private fun restoreLocalPlayback() {
        scope.launch {
            val snapshot = snapshotStore.read() ?: return@launch
            if (snapshot.connectionKey != connectionKey(settings.snapshot())) return@launch
            val current = snapshot.current?.takeIf { it.key > 0 && it.ready } ?: return@launch
            val session = snapshot.sessionId ?: return@launch
            if (session.isBlank() || _ui.value.current != null || player.playWhenReady) return@launch
            generation++
            pendingActions.clear()
            pendingActions.addAll(snapshot.pendingActions.takeLast(MAX_PENDING_ACTIONS))
            playedHistory.clear()
            playedHistory.addAll(snapshot.history.takeLast(MAX_HISTORY))
            needsRemoteClaim = false
            networkOffline = true
            _ui.update {
                it.copy(
                    sessionId = session,
                    queue = snapshot.queue,
                    fixed = snapshot.fixed,
                    mode = snapshot.mode,
                    maturity = snapshot.maturity,
                    anchor = snapshot.anchor,
                    stationName = snapshot.stationName,
                    repeatOne = snapshot.repeatOne,
                    repeatAll = snapshot.repeatAll,
                    ended = snapshot.ended,
                    error = null,
                    busy = false,
                )
            }
            player.repeatMode = if (snapshot.repeatOne) Player.REPEAT_MODE_ONE else Player.REPEAT_MODE_OFF
            installTrack(current, safePlaybackPosition(snapshot.positionSec, current.duration ?: 0.0),
                snapshot.listenedSec, resumed = true, item = mediaItem(current))
            if (snapshot.ended) _ui.update { it.copy(ended = true) }
            persistSnapshot()
            scheduleReconnect()
        }
    }

    private suspend fun serverReachable(): Boolean = withTimeoutOrNull(3_000L) {
        try {
            api.playbackState()
            true
        } catch (e: CancellationException) {
            throw e
        } catch (_: ApiException) {
            true
        } catch (_: Exception) {
            false
        }
    } ?: false

    private fun Throwable.hasTransientCause(): Boolean {
        val seen = HashSet<Throwable>()
        var cause: Throwable? = this
        while (cause != null && seen.add(cause)) {
            if (PlaybackRetry.isTransient(cause)) return true
            cause = cause.cause
        }
        return false
    }

    /** Restore once while idle; no autoplay, claim, or duplicate listening event. */
    fun restoreIfIdle(refreshPaused: Boolean = false) {
        if (_ui.value.current != null && !refreshPaused) return
        val expected = generation
        restorer.request { generation == expected }
    }

    fun stop(connection: ServerConnection = sessionConnection) {
        AppLog.i("Playback", "stop")
        pendingClose.clear()
        failures.reset()
        startGate.pause()
        val snapshot = _ui.value
        val stoppedState = snapshot.current?.takeIf { ownsPlayback && !syncUnavailable }?.let {
            PlaybackState(snapshot.sessionId.orEmpty(), it.key,
                safePlaybackPosition(player.currentPosition / 1000.0, _progress.value.durationSec),
                listenedSec, false, connection.clientId)
        }
        val stoppedConnection = connection
        generation++
        val expected = generation
        if (stoppedState != null) scope.launch {
            syncMutex.withLock {
                if (generation == expected) {
                    try { MusikApi(stoppedConnection).savePlaybackState(stoppedState, false) }
                    catch (e: CancellationException) { throw e }
                    catch (_: Exception) { /* Logout/stop is local even when the server is unavailable. */ }
                }
            }
        }
        loadJob?.cancel()
        restorer.cancel()
        prefetchJob?.cancel()
        ownsPlayback = false
        syncTicker?.cancel()
        syncJob?.cancel()
        reconnectJob?.cancel()
        reconnectJob = null
        syncError = null
        syncUnavailable = false
        networkOffline = false
        needsRemoteClaim = false
        pendingActions.clear()
        playedHistory.clear()
        snapshotStore.clear()
        player.stop()
        player.repeatMode = Player.REPEAT_MODE_OFF
        player.clearMediaItems()
        ticker?.cancel()
        _ui.value = PlayerUi()
    }

    private fun startPlaybackService() {
        AppLog.i("Service", "start foreground playback service")
        ContextCompat.startForegroundService(context, Intent(context, PlaybackService::class.java))
    }
}
