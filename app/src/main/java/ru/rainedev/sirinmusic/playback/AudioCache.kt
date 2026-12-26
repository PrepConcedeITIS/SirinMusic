package ru.rainedev.sirinmusic.playback

import android.content.Context
import androidx.annotation.OptIn
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.cache.Cache
import androidx.media3.datasource.cache.ContentMetadata
import androidx.media3.datasource.cache.NoOpCacheEvictor
import androidx.media3.datasource.cache.SimpleCache
import androidx.media3.database.StandaloneDatabaseProvider
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import ru.rainedev.sirinmusic.AppLog
import java.io.File

/**
 * Read-through кеш очереди: проигранные и prefetch-треки оседают в постоянном
 * хранилище приложения (no_backup — не включается в бэкап Android и не вымыется
 * очисткой кеша системой, в отличие от cacheDir). Пользовательский лимит
 * применяется после предзагрузки; ноль означает «без лимита». Ручные загрузки
 * закреплены ([pin]) и trimTo их не вытесняет. Очистка не трогает обложки,
 * настройки и историю.
 */
@OptIn(UnstableApi::class)
class AudioCache(context: Context) {
    private val mutex = Mutex()

    /** Ключи ручных загрузок (URL потока): trimTo их не вытесняет — трек «сохранён». */
    private val pinned = mutableSetOf<String>()

    /** SimpleCache обязан существовать в одном экземпляре на каталог — живёт в SirinApp. */
    val cache: Cache = SimpleCache(
        audioDir(context),
        NoOpCacheEvictor(),
        StandaloneDatabaseProvider(context),
    )

    fun pin(key: String) = synchronized(pinned) { pinned.add(key) }

    fun unpin(key: String) = synchronized(pinned) { pinned.remove(key) }

    fun unpinAll() = synchronized(pinned) { pinned.clear() }

    suspend fun bytes(): Long = withContext(Dispatchers.IO) { cache.cacheSpace }

    /**
     * True only when the complete response is on disk. A partially downloaded
     * track still needs the network for its tail and is not safe for offline
     * playback.
     */
    suspend fun isFullyCached(url: String): Boolean = withContext(Dispatchers.IO) {
        runCatching {
            val length = ContentMetadata.getContentLength(cache.getContentMetadata(url))
            length > 0L && cache.getCachedBytes(url, 0L, length) >= length
        }.getOrDefault(false)
    }

    suspend fun clear() = mutex.withLock {
        withContext(Dispatchers.IO) {
            // Играющий сейчас трек держит спан — SimpleCache его не отдаст, остальное удалится.
            cache.keys.forEach { cache.removeResource(it) }
        }
    }

    /**
     * Вытесняет самые старые незакрепленные ресурсы, пока кеш не впишется в лимит.
     * Ручные загрузки не вытесняются никогда: если лимит держат именно они, кеш
     * остаётся больше лимита — пользователь скачал трек намеренно. Занятые
     * ресурсы SimpleCache пропускает сам.
     */
    suspend fun trimTo(limit: Long) = mutex.withLock {
        withContext(Dispatchers.IO) {
            if (limit <= 0) return@withContext
            if (cache.cacheSpace <= limit) return@withContext
            val pinnedSnapshot = synchronized(pinned) { pinned.toSet() }
            // Playback can create/remove spans concurrently, so a key from the snapshot may
            // already have no spans by the time we inspect it. Skip such keys instead of
            // calling minOf() on an empty collection.
            val resources = cache.keys.mapNotNull { key ->
                val spans = runCatching { cache.getCachedSpans(key).toList() }.getOrNull().orEmpty()
                if (spans.isEmpty()) null
                else CacheTrim.Resource(key, spans.sumOf { it.length }, spans.minOf { it.lastTouchTimestamp })
            }
            for (key in CacheTrim.evictionOrder(resources, pinnedSnapshot)) {
                if (cache.cacheSpace <= limit) break
                runCatching { cache.removeResource(key) }
            }
        }
    }

    private companion object {
        const val DEFAULT_LIMIT_BYTES: Long = 300L * 1024 * 1024

        /**
         * Постоянный каталог кеша. Старая версия держала его в cacheDir — система
         * вымыла бы скачанные треки при нехватке места или очистке кеша; один раз
         * переносим переименованием (та же ФС, индекс media3 живёт в databases/,
         * а uid-файл кеша едет внутри каталога).
         */
        fun audioDir(context: Context): File {
            val dir = File(context.noBackupFilesDir ?: context.filesDir, "audio_cache")
            val legacy = File(context.cacheDir, "audio_cache")
            if (!dir.exists() && legacy.isDirectory && !legacy.renameTo(dir)) {
                AppLog.w("AudioCache", "failed to migrate audio cache from cacheDir; starting fresh")
            }
            return dir
        }
    }
}

/** Выборка ресурсов кеша для вытеснения: чистая логика без Android и SimpleCache. */
internal object CacheTrim {
    /** Ресурс кеша: ключ, суммарный размер и время самого старого спана. */
    data class Resource(val key: String, val bytes: Long, val oldestTouch: Long)

    /** Порядок вытеснения: от самых старых; закрепленные (скачанные) не вытесняются. */
    fun evictionOrder(resources: List<Resource>, pinned: Set<String>): List<String> =
        resources.filterNot { it.key in pinned }
            .sortedBy { it.oldestTouch }
            .map { it.key }
}