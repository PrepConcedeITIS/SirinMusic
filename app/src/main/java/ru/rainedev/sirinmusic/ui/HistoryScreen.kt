package ru.rainedev.sirinmusic.ui

import ru.rainedev.sirinmusic.R
import ru.rainedev.sirinmusic.appLocale
import ru.rainedev.sirinmusic.historyPlayCount
import ru.rainedev.sirinmusic.strings
import android.app.DatePickerDialog
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Favorite
import androidx.compose.material.icons.rounded.SkipNext
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.CancellationException
import ru.rainedev.sirinmusic.data.HistoryEvent
import ru.rainedev.sirinmusic.data.HistoryReply
import ru.rainedev.sirinmusic.data.MusikApi
import ru.rainedev.sirinmusic.data.Track
import java.time.Instant
import java.time.LocalDate
import java.time.LocalTime
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.time.temporal.ChronoUnit
import kotlin.math.roundToInt

/**
 * Экран «История»: 8 табов — сегодня и шесть дней до него, плюс таб произвольной
 * даты (системный выбор даты). Данные — GET /api/history; UTC-метки ts приводятся
 * к TZ устройства, группировка по дням тоже локальная.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun HistoryScreen(api: MusikApi, contentPadding: PaddingValues, onPlayTrack: (Track) -> Unit) {
    val context = LocalContext.current
    // Активный таб: 0 = сегодня … 6 = шесть дней назад; customDay != null — активен таб даты.
    var activeOffset by rememberSaveable { mutableIntStateOf(0) }
    var customDay by rememberSaveable { mutableStateOf<String?>(null) }
    var windowReply by remember { mutableStateOf<HistoryReply?>(null) }
    var customReply by remember { mutableStateOf<HistoryReply?>(null) }
    var loading by remember { mutableStateOf(true) }
    var error by remember { mutableStateOf<String?>(null) }
    var retry by rememberSaveable { mutableIntStateOf(0) }

    val today = remember { LocalDate.now() }
    val windowStart = today.minusDays(6)

    // Скользящее окно: сегодня и шесть дней до него.
    LaunchedEffect(api, retry) {
        loading = true; error = null; windowReply = null
        try {
            val zone = ZoneId.systemDefault()
            val from = windowStart.atStartOfDay(zone).toInstant().toString()
            val to = today.plusDays(1).atStartOfDay(zone).toInstant().toString()
            windowReply = api.history(from, to)
        } catch (e: CancellationException) { throw e }
        catch (e: Exception) { error = e.message ?: strings(R.string.history_load_error) }
        finally { loading = false }
    }
    // Произвольная дата вне окна: отдельный запрос одного дня.
    LaunchedEffect(api, retry, customDay) {
        val key = customDay ?: return@LaunchedEffect
        loading = true; error = null; customReply = null
        try {
            val date = LocalDate.parse(key)
            val zone = ZoneId.systemDefault()
            val from = date.atStartOfDay(zone).toInstant().toString()
            val to = date.plusDays(1).atStartOfDay(zone).toInstant().toString()
            customReply = api.history(from, to)
        } catch (e: CancellationException) { throw e }
        catch (e: Exception) { error = e.message ?: strings(R.string.history_load_error) }
        finally { loading = false }
    }

    val locale = appLocale()
    val tabFormatter = remember(locale) { DateTimeFormatter.ofPattern("EEE, d MMM", locale) }
    val headerFormatter = remember(locale) { DateTimeFormatter.ofPattern("EEEE, d MMMM", locale) }
    val headerFormatterYear = remember(locale) { DateTimeFormatter.ofPattern("EEEE, d MMMM yyyy", locale) }
    val tabDateFormatter = remember(locale) { DateTimeFormatter.ofPattern("d MMMM", locale) }
    val tabDateFormatterYear = remember(locale) { DateTimeFormatter.ofPattern("d MMMM yyyy", locale) }
    val timeFormatter = remember(locale) { DateTimeFormatter.ofPattern("HH:mm", locale) }

    fun openDatePicker() {
        val initial = customDay?.let { runCatching { LocalDate.parse(it) }.getOrNull() } ?: today
        DatePickerDialog(context, { _, year, month, day ->
            val picked = LocalDate.of(year, month + 1, day)
            if (!picked.isAfter(today) && !picked.isBefore(windowStart)) {
                // Внутри скользящего окна — переключаемся на соответствующий таб дня.
                customDay = null
                activeOffset = ChronoUnit.DAYS.between(picked, today).toInt()
            } else {
                customDay = picked.toString()
            }
        }, initial.year, initial.monthValue, initial.dayOfMonth).show()
    }

    val reply = if (customDay != null) customReply else windowReply
    val day = customDay?.let { runCatching { LocalDate.parse(it) }.getOrNull() }
        ?: today.minusDays(activeOffset.toLong())
    val dayHistory = remember(reply, day) { buildDayHistory(reply?.events.orEmpty(), day) }

    Column(Modifier.fillMaxSize()) {
        PrimaryScrollableTabRow(
            selectedTabIndex = if (customDay != null) 7 else activeOffset,
            edgePadding = 8.dp,
            containerColor = MaterialTheme.colorScheme.background,
        ) {
            repeat(7) { offset ->
                val label = when (offset) {
                    0 -> strings(R.string.history_today)
                    1 -> strings(R.string.history_yesterday)
                    else -> tabFormatter.format(today.minusDays(offset.toLong()))
                }
                Tab(selected = customDay == null && activeOffset == offset,
                    onClick = { customDay = null; activeOffset = offset }) {
                    Text(label, modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp))
                }
            }
            Tab(selected = customDay != null, onClick = ::openDatePicker) {
                val label = customDay?.let { key ->
                    runCatching { LocalDate.parse(key) }.getOrNull()?.let { d ->
                        if (d.year == today.year) tabDateFormatter.format(d) else tabDateFormatterYear.format(d)
                    }
                }
                Text(label ?: strings(R.string.history_date_tab),
                    modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp))
            }
        }
        if (reply?.truncated == true) {
            Text(strings(R.string.history_truncated), style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(horizontal = 16.dp, vertical = 2.dp))
        }
        if (error != null) {
            Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp)) {
                Text(error!!, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.error)
                TextButton(onClick = { retry++ }) { Text(strings(R.string.history_retry)) }
            }
        }
        if (loading && reply == null && error == null) {
            LinearProgressIndicator(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp))
        }
        LazyColumn(state = rememberLazyListState(), modifier = Modifier.fillMaxSize(), contentPadding = contentPadding) {
            item {
                // Заголовок дня: полная дата, метка «Сегодня/Вчера» и статистика.
                val chip = when (day) {
                    today -> strings(R.string.history_today)
                    today.minusDays(1) -> strings(R.string.history_yesterday)
                    else -> null
                }
                val title = if (day.year == today.year) headerFormatter.format(day) else headerFormatterYear.format(day)
                Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 6.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(title, style = MaterialTheme.typography.titleSmall, modifier = Modifier.weight(1f, fill = false))
                        if (chip != null) {
                            Spacer(Modifier.width(8.dp))
                            Surface(shape = MaterialTheme.shapes.small, color = MaterialTheme.colorScheme.secondaryContainer) {
                                Text(chip, style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.onSecondaryContainer,
                                    modifier = Modifier.padding(horizontal = 8.dp, vertical = 2.dp))
                            }
                        }
                    }
                    if (dayHistory.plays > 0 || dayHistory.minutes > 0) {
                        Text(dayHistory.stats(), style = MaterialTheme.typography.labelMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                }
            }
            // Пустой экран — только когда ответ уже пришёл: во время загрузки
            // кастомного дня показываем прогресс, при ошибке — сообщение с «Повторить».
            if (dayHistory.listens.isEmpty() && reply != null) {
                item {
                    Text(strings(R.string.history_empty_day), style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp))
                }
            } else {
                items(dayHistory.listens.size) { index ->
                    val listen = dayHistory.listens[index]
                    Row(
                        Modifier.fillMaxWidth().clickable { onPlayTrack(listen.asTrack()) }
                            .padding(horizontal = 16.dp, vertical = 6.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text(listen.time.format(timeFormatter), style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.width(52.dp))
                        Text(listen.label(), style = MaterialTheme.typography.bodyMedium,
                            maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f))
                        if (listen.liked) {
                            Icon(Icons.Rounded.Favorite, strings(R.string.history_badge_like),
                                tint = MaterialTheme.colorScheme.primary,
                                modifier = Modifier.size(16.dp).padding(start = 4.dp))
                        }
                        if (listen.skipped) {
                            Icon(Icons.Rounded.SkipNext, strings(R.string.history_badge_skip),
                                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier.size(16.dp).padding(start = 4.dp))
                        }
                    }
                }
            }
        }
    }
}

/** Строка истории: одно событие прослушивания. Один трек может встречаться за день
 *  несколько раз — по строке на каждое воспроизведение; бейджи — за весь день. */
private class HistoryListen(
    val time: LocalTime,
    val trackId: Long,
    val artist: String,
    val title: String,
    val duration: Double?,
    val liked: Boolean,
    val skipped: Boolean,
) {
    fun label(): String {
        val artistName = artist.trim()
        val titleName = title.trim()
        return when {
            artistName.isNotBlank() && titleName.isNotBlank() -> "$artistName — $titleName"
            titleName.isNotBlank() -> titleName
            else -> "#$trackId"
        }
    }

    /** Минимальный трек: сервер резолвит поток по id (как FavoriteEntry.asTrack). */
    fun asTrack(): Track = Track(
        trackId = trackId,
        artist = artist.ifBlank { null },
        title = title.ifBlank { null },
        duration = duration,
    )
}

/** Секция одного дня: прослушивания по возрастанию времени + статистика. */
private class DayHistory(
    val date: LocalDate,
    val listens: List<HistoryListen>,
    val plays: Int,
    val minutes: Int,
) {
    fun stats(): String = buildString {
        if (plays > 0) append(historyPlayCount(plays))
        if (minutes > 0) {
            if (plays > 0) append(" · ")
            append("$minutes ${strings(R.string.history_minutes)}")
        }
    }
}

/**
 * События одного дня → строки по возрастанию времени. ts (UTC) переводится в
 * локальную дату; прослушивания = {track_start, start} — по строке на каждое
 * воспроизведение, минуты = сумма listened_sec из {track_end, finish, skip}.
 * Бейджи like/skip собираются за весь день и навешиваются на все строки трека.
 */
private fun buildDayHistory(events: List<HistoryEvent>, date: LocalDate): DayHistory {
    val zone = ZoneId.systemDefault()
    val liked = mutableSetOf<Long>()
    val skipped = mutableSetOf<Long>()
    val raw = mutableListOf<Pair<LocalTime, HistoryEvent>>()
    var plays = 0
    var listenedSec = 0.0
    for (event in events) {
        val zoned = runCatching { Instant.parse(event.ts).atZone(zone) }.getOrNull() ?: continue
        if (zoned.toLocalDate() != date) continue
        when (event.action) {
            "track_start", "start" -> {
                plays++
                raw += zoned.toLocalTime() to event
            }
            "track_end", "finish" -> listenedSec += event.listenedSec ?: 0.0
            "skip" -> {
                listenedSec += event.listenedSec ?: 0.0
                skipped += event.trackId
            }
            "like" -> liked += event.trackId
        }
    }
    val listens = raw.map { (time, event) ->
        HistoryListen(
            time = time,
            trackId = event.trackId,
            artist = event.artist,
            title = event.title,
            duration = event.durationSec,
            liked = event.trackId in liked,
            skipped = event.trackId in skipped,
        )
    }.sortedBy { it.time }
    return DayHistory(date, listens, plays, (listenedSec / 60.0).roundToInt())
}
