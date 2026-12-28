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
import androidx.compose.material.icons.rounded.SkipNext
import androidx.compose.material.icons.rounded.CalendarMonth
import androidx.compose.material.icons.rounded.ChevronLeft
import androidx.compose.material.icons.rounded.ChevronRight
import androidx.compose.material.icons.rounded.Favorite
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.CancellationException
import ru.rainedev.sirinmusic.data.HistoryEvent
import ru.rainedev.sirinmusic.data.HistoryReply
import ru.rainedev.sirinmusic.data.MusikApi
import ru.rainedev.sirinmusic.data.Track
import java.time.DayOfWeek
import java.time.Instant
import java.time.LocalDate
import java.time.LocalTime
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.time.temporal.ChronoUnit
import kotlin.math.roundToInt

/**
 * Экран «История»: неделя (ПН–ВС) в локальном часовом поясе устройства, 7 секций
 * по дням. Данные — GET /api/history; UTC-метки ts приводятся к TZ устройства,
 * группировка по дням тоже локальная.
 */
@Composable
fun HistoryScreen(api: MusikApi, contentPadding: PaddingValues, onPlayTrack: (Track) -> Unit) {
    val context = LocalContext.current
    // Понедельник отображаемой недели (epochDay) — LocalDate сам по себе не saveable.
    var weekStart by rememberSaveable { mutableIntStateOf(LocalDate.now().with(DayOfWeek.MONDAY).toEpochDay().toInt()) }
    var retry by rememberSaveable { mutableIntStateOf(0) }
    var reply by remember(weekStart, api) { mutableStateOf<HistoryReply?>(null) }
    var loading by remember(weekStart, api) { mutableStateOf(true) }
    var error by remember(weekStart, api) { mutableStateOf<String?>(null) }
    var scrollTarget by rememberSaveable { mutableIntStateOf(-1) }
    val listState = rememberLazyListState()

    LaunchedEffect(api, weekStart, retry) {
        loading = true; error = null; reply = null
        try {
            val monday = LocalDate.ofEpochDay(weekStart.toLong())
            val zone = ZoneId.systemDefault()
            // Границы недели — локальный понедельник и следующий понедельник; сервер ждёт UTC RFC3339.
            val from = monday.atStartOfDay(zone).toInstant().toString()
            val to = monday.plusDays(7).atStartOfDay(zone).toInstant().toString()
            reply = api.history(from, to)
        } catch (e: CancellationException) { throw e }
        catch (e: Exception) { error = e.message ?: strings(R.string.history_load_error) }
        finally { loading = false }
    }
    // Прокрутка к дню после выбора даты (или «Сегодня») — только когда данные загрузились.
    LaunchedEffect(scrollTarget, reply, error) {
        if (scrollTarget >= 0 && reply != null && error == null) {
            listState.scrollToItem(scrollTarget)
            scrollTarget = -1
        }
    }

    val monday = remember(weekStart) { LocalDate.ofEpochDay(weekStart.toLong()) }
    val days = remember(reply, monday) { buildDayHistories(reply?.events.orEmpty(), monday) }
    val locale = appLocale()
    val today = remember { LocalDate.now() }
    val dayFormatter = remember(locale) { DateTimeFormatter.ofPattern("EEE, d MMM", locale) }
    val dayFormatterWithYear = remember(locale) { DateTimeFormatter.ofPattern("EEE, d MMM yyyy", locale) }
    val timeFormatter = remember(locale) { DateTimeFormatter.ofPattern("HH:mm", locale) }
    val weekHeader = remember(monday, locale) { formatWeekHeader(monday, locale) }

    fun goToDate(date: LocalDate) {
        val newMonday = date.with(DayOfWeek.MONDAY)
        weekStart = newMonday.toEpochDay().toInt()
        scrollTarget = ChronoUnit.DAYS.between(newMonday, date).toInt()
    }

    Column(Modifier.fillMaxSize()) {
        Row(
            Modifier.fillMaxWidth().padding(horizontal = 4.dp, vertical = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            IconButton(onClick = { weekStart -= 7 }) {
                Icon(Icons.Rounded.ChevronLeft, strings(R.string.history_prev_week))
            }
            Text(weekHeader, style = MaterialTheme.typography.titleMedium, maxLines = 1,
                overflow = TextOverflow.Ellipsis, textAlign = TextAlign.Center,
                modifier = Modifier.weight(1f))
            IconButton(onClick = { weekStart += 7 }) {
                Icon(Icons.Rounded.ChevronRight, strings(R.string.history_next_week))
            }
            IconButton(onClick = {
                val now = LocalDate.now()
                // Platform-dialog проще и стабильнее experimental M3 DatePicker.
                DatePickerDialog(context, { _, year, month, day ->
                    goToDate(LocalDate.of(year, month + 1, day))
                }, now.year, now.monthValue, now.dayOfMonth).show()
            }) {
                Icon(Icons.Rounded.CalendarMonth, strings(R.string.history_pick_date))
            }
            TextButton(onClick = { goToDate(LocalDate.now()) }) { Text(strings(R.string.history_today)) }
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
        LazyColumn(state = listState, modifier = Modifier.fillMaxSize(), contentPadding = contentPadding) {
            items(7) { index ->
                DaySection(days[index], today, dayFormatter, dayFormatterWithYear, timeFormatter, onPlayTrack)
            }
        }
    }
}

@Composable
private fun DaySection(
    day: DayHistory,
    today: LocalDate,
    dayFormatter: DateTimeFormatter,
    dayFormatterWithYear: DateTimeFormatter,
    timeFormatter: DateTimeFormatter,
    onPlayTrack: (Track) -> Unit,
) {
    val title = when (day.date) {
        today -> strings(R.string.history_today)
        today.minusDays(1) -> strings(R.string.history_yesterday)
        else -> (if (day.date.year == today.year) dayFormatter else dayFormatterWithYear).format(day.date)
    }
    Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 6.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(title, style = MaterialTheme.typography.titleSmall, modifier = Modifier.weight(1f, fill = false))
            if (day.plays > 0 || day.minutes > 0) {
                Spacer(Modifier.width(8.dp))
                Text(day.stats(), style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
        if (day.listens.isEmpty()) {
            // Будущие дни остаются пустыми; прошедшие без событий — приглушённая метка.
            if (!day.date.isAfter(today)) {
                Text(strings(R.string.history_empty_day), style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(top = 4.dp))
            }
        } else {
            day.listens.forEach { listen ->
                Row(
                    Modifier.fillMaxWidth().clickable { onPlayTrack(listen.asTrack()) }.padding(vertical = 6.dp),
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
 * События newest-first → 7 секций ПН–ВС. ts (UTC) переводится в локальную дату;
 * прослушивания = {track_start, start} — по строке на каждое воспроизведение,
 * минуты = сумма listened_sec из {track_end, finish, skip}. Бейджи like/skip
 * собираются за весь день и навешиваются на все строки трека этого дня.
 */
private fun buildDayHistories(events: List<HistoryEvent>, monday: LocalDate): List<DayHistory> {
    val zone = ZoneId.systemDefault()
    val likedByDay = Array(7) { mutableSetOf<Long>() }
    val skippedByDay = Array(7) { mutableSetOf<Long>() }
    val plays = IntArray(7)
    val listenedSec = DoubleArray(7)
    // Строки строятся после полного прохода: бейдж зависит от like/skip всего дня,
    // а порядок событий с сервера newest-first не гарантирует, что like придёт раньше.
    val rawByDay = Array(7) { mutableListOf<Pair<LocalTime, HistoryEvent>>() }
    for (event in events) {
        val zoned = runCatching { Instant.parse(event.ts).atZone(zone) }.getOrNull() ?: continue
        val index = ChronoUnit.DAYS.between(monday, zoned.toLocalDate()).toInt()
        if (index !in 0..6) continue
        when (event.action) {
            "track_start", "start" -> {
                plays[index]++
                rawByDay[index] += zoned.toLocalTime() to event
            }
            "track_end", "finish" -> listenedSec[index] += event.listenedSec ?: 0.0
            "skip" -> {
                listenedSec[index] += event.listenedSec ?: 0.0
                skippedByDay[index] += event.trackId
            }
            "like" -> likedByDay[index] += event.trackId
        }
    }
    return (0..6).map { index ->
        val listens = rawByDay[index].map { (time, event) ->
            HistoryListen(
                time = time,
                trackId = event.trackId,
                artist = event.artist,
                title = event.title,
                duration = event.durationSec,
                liked = event.trackId in likedByDay[index],
                skipped = event.trackId in skippedByDay[index],
            )
        }.sortedBy { it.time }
        DayHistory(monday.plusDays(index.toLong()), listens, plays[index], (listenedSec[index] / 60.0).roundToInt())
    }
}

/** «22–28 дек 2026» (один месяц) или «28 дек – 3 янв 2027» (сквозь границу). */
private fun formatWeekHeader(monday: LocalDate, locale: java.util.Locale): String {
    val sunday = monday.plusDays(6)
    return if (monday.month == sunday.month && monday.year == sunday.year) {
        val sameMonth = DateTimeFormatter.ofPattern("MMM yyyy", locale)
        "${monday.dayOfMonth}–${sunday.dayOfMonth} ${sameMonth.format(sunday)}"
    } else {
        val dayMonth = DateTimeFormatter.ofPattern("d MMM", locale)
        "${dayMonth.format(monday)} – ${dayMonth.format(sunday)} ${sunday.year}"
    }
}
