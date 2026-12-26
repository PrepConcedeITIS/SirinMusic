package ru.rainedev.sirinmusic.downloads

import android.content.Context
import android.content.SharedPreferences
import kotlinx.serialization.Serializable
import kotlinx.serialization.decodeFromString
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import ru.rainedev.sirinmusic.data.Track

/**
 * Трек, целиком скачанный в кеш музыки: его id и путь потока. Хранится путь,
 * а не полный URL: URL выводится из текущего адреса сервера, поэтому запись
 * переживает смену сервера, а чужая (кеш под новым адресом не лежит)
 * отваливается при сверке с кешем.
 *
 * Метаданные (title/artist/album/duration) пишутся в момент загрузки — они
 * нужны разделу «Скачанное» в библиотеке, чтобы список открывался сразу и
 * офлайн. У записей старой версии полей нет: они долечиваются с сервера
 * (GET /api/tracks/{id}) и дописываются в хранилище.
 */
@Serializable
data class DownloadRecord(
    val trackId: Long,
    val streamPath: String,
    val title: String? = null,
    val artist: String? = null,
    val album: String? = null,
    val duration: Double? = null,
)

/** Запись как проигрываемый трек: id и путь потока достаточно для очереди и стрима. */
fun DownloadRecord.toTrack(): Track = Track(
    id = trackId,
    title = title,
    artist = artist,
    album = album,
    duration = duration,
    stream = streamPath,
)

internal object DownloadRecordCodec {
    private val json = Json { ignoreUnknownKeys = true }
    fun encode(records: List<DownloadRecord>): String = json.encodeToString(records)
    fun decode(text: String): List<DownloadRecord>? =
        runCatching { json.decodeFromString<List<DownloadRecord>>(text) }.getOrNull()
}

/**
 * Сохранённое состояние «скачано»: переживает перезапуск процесса, чтобы UI
 * сразу показывал треки, которые кеш музыки действительно держит.
 */
class DownloadRecordStore(context: Context) {
    private val prefs: SharedPreferences =
        context.applicationContext.getSharedPreferences("sirin_downloads", Context.MODE_PRIVATE)

    fun read(): List<DownloadRecord> =
        prefs.getString(KEY_RECORDS, null)?.let(DownloadRecordCodec::decode).orEmpty()

    fun write(records: List<DownloadRecord>) {
        runCatching { prefs.edit().putString(KEY_RECORDS, DownloadRecordCodec.encode(records)).apply() }
    }

    fun clear() {
        runCatching { prefs.edit().remove(KEY_RECORDS).apply() }
    }

    private companion object {
        const val KEY_RECORDS = "records"
    }
}
