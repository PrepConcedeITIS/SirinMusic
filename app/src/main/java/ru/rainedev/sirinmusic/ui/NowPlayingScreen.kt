package ru.rainedev.sirinmusic.ui

import ru.rainedev.sirinmusic.R
import ru.rainedev.sirinmusic.strings
import ru.rainedev.sirinmusic.data.Track
import kotlinx.coroutines.delay
import androidx.compose.foundation.interaction.DragInteraction
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Favorite
import androidx.compose.material.icons.rounded.FavoriteBorder
import androidx.compose.material.icons.rounded.Pause
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.Repeat
import androidx.compose.material.icons.rounded.RepeatOne
import androidx.compose.material.icons.rounded.SkipNext
import androidx.compose.material.icons.rounded.SkipPrevious
import androidx.compose.material.icons.rounded.Delete
import androidx.compose.material.icons.rounded.ThumbDown
import androidx.compose.material.icons.rounded.ThumbUp
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.SwipeToDismissBox
import androidx.compose.material3.SwipeToDismissBoxValue
import androidx.compose.material3.rememberSwipeToDismissBoxState
import androidx.compose.material3.TextButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Slider
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import ru.rainedev.sirinmusic.playback.PlayerUi
import ru.rainedev.sirinmusic.playback.PlaybackProgress
import ru.rainedev.sirinmusic.ui.theme.musikMono

/**
 * Строка очереди со свайпом справа налево: удаление подтверждается сервером,
 * поэтому строка никогда не «остаётся удалённой» — список приходит ответом.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun SwipeToRemoveRow(onRemove: () -> Unit, content: @Composable () -> Unit) {
    var pending by remember { mutableStateOf(false) }
    LaunchedEffect(pending) { if (pending) { delay(700); pending = false } }
    SwipeToDismissBox(
        state = rememberSwipeToDismissBoxState(
            confirmValueChange = { value ->
                if (value == SwipeToDismissBoxValue.EndToStart && !pending) {
                    pending = true
                    onRemove()
                }
                false
            },
        ),
        backgroundContent = {
            Box(
                Modifier.fillMaxSize().background(MaterialTheme.colorScheme.errorContainer),
                contentAlignment = Alignment.CenterEnd,
            ) {
                Icon(Icons.Rounded.Delete, strings(R.string.queue_remove),
                    tint = MaterialTheme.colorScheme.onErrorContainer,
                    modifier = Modifier.padding(end = 24.dp))
            }
        },
        enableDismissFromStartToEnd = false,
        enableDismissFromEndToStart = true,
    ) { content() }
}

@Composable
fun NowPlayingScreen(
    ui: PlayerUi,
    progress: PlaybackProgress,
    artworkUrl: (String?, Int) -> String?,
    onToggle: () -> Unit,
    onSkip: () -> Unit,
    onDislike: () -> Unit,
    onFavorite: () -> Unit,
    onSeek: (Double) -> Unit,
    onJump: (Long, Int) -> Unit,
    contentPadding: PaddingValues,
    onLike: () -> Unit,
    onLyrics: () -> Unit,
    onAddToPlaylist: () -> Unit,
    onRadioFromTrack: () -> Unit,
    onToggleRepeat: () -> Unit,
    favoriteBusy: Boolean,
    onPrevious: () -> Unit,
    onTuneRadio: (String) -> Unit,
    onOpenArtist: (String) -> Unit,
    onOpenAlbum: (Track) -> Unit,
    onRemoveQueue: (Int) -> Unit,
) {
    var longPressTrack by remember { mutableStateOf<Track?>(null) }
    val track = ui.current
    val seekKey = ui.sessionId to track
    val activeSeekKey by rememberUpdatedState(seekKey)
    val canSeek by rememberUpdatedState(track != null && !ui.busy && progress.durationSec > 0)
    var seekPosition by remember(seekKey) { mutableStateOf<Float?>(null) }
    val seekInteractions = remember(seekKey) { MutableInteractionSource() }
    LaunchedEffect(canSeek) { if (!canSeek) seekPosition = null }
    LaunchedEffect(seekInteractions) {
        seekInteractions.interactions.collect { interaction ->
            if (interaction is DragInteraction.Cancel) seekPosition = null
        }
    }
    val information: @Composable () -> Unit = {
        // rainedev now-stage: обложка и метаданные живут в единой surface-панели
        // со скруглением 32 (.now-stage), а не на общем фоне страницы.
        Surface(
            modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp),
            shape = MaterialTheme.shapes.extraLarge,
            color = MaterialTheme.colorScheme.surface,
        ) {
        Column(
            Modifier.fillMaxWidth().padding(24.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            BoxWithConstraints {
                SwipeableArtwork(
                    url = artworkUrl(track?.artworkPath, 640),
                    size = maxWidth.coerceAtMost(320.dp),
                    trackKey = track?.key,
                    enabled = track != null && !ui.busy,
                    onNext = onSkip,
                    onPrevious = onPrevious,
                )
            }

            Text(
                track?.title ?: strings(R.string.lyrics_screen_2),
                // .now-meta h2 с веба: крупный заголовок.
                style = MaterialTheme.typography.headlineMedium,
                textAlign = TextAlign.Center,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.padding(top = 20.dp),
            )
            // Каждому соавтору — своя ссылка, альбом — своя: как np-link в веб-плеере.
            val trackArtists = track?.let { trackArtistSegments(it) }.orEmpty()
            val albumName = track?.album?.trim().orEmpty()
            if (trackArtists.isNotEmpty() || albumName.isNotEmpty()) {
                FlowRow(
                    horizontalArrangement = Arrangement.Center,
                    modifier = Modifier.fillMaxWidth().padding(top = 4.dp),
                ) {
                    trackArtists.forEach { name ->
                        TextButton(onClick = { onOpenArtist(name) }) {
                            Text(name, style = MaterialTheme.typography.bodyMedium)
                        }
                    }
                    if (albumName.isNotEmpty() && track != null) {
                        TextButton(onClick = { onOpenAlbum(track) }) {
                            Text(albumName, style = MaterialTheme.typography.bodyMedium)
                        }
                    }
                }
            }
            trackWhyLabel(track)?.let { reason ->
                Text(reason, style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    textAlign = TextAlign.Center,
                    modifier = Modifier.padding(top = 8.dp))
            }
            // Метка станции «радио от: …» — как mode-label в веб-плеере.
            ui.stationName?.takeIf { it.isNotBlank() }?.let { name ->
                Text(name, style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.primary,
                    textAlign = TextAlign.Center,
                    modifier = Modifier.padding(top = 4.dp))
            }

        }
        }
    }
    // Measured outside the scrolling content, so metadata cannot displace playback actions.
    val controls: @Composable () -> Unit = {
        Column(Modifier.fillMaxWidth().padding(top = 4.dp)) {
            // Мягкая граница: линия с затуханием к краям вместо жёсткой черты.
            val edge = MaterialTheme.colorScheme.outline
            Box(
                Modifier.fillMaxWidth().padding(bottom = 8.dp).height(1.dp)
                    .background(Brush.horizontalGradient(listOf(Color.Transparent, edge, edge, Color.Transparent)))
            )
            Column(
                Modifier.fillMaxWidth().padding(start = 24.dp, end = 24.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                Slider(
                value = (seekPosition ?: progress.positionSec.toFloat()).coerceIn(0f, progress.durationSec.toFloat().coerceAtLeast(1f)),
                enabled = canSeek,
                interactionSource = seekInteractions,
                onValueChange = { seekPosition = it },
                onValueChangeFinished = {
                    val position = seekPosition
                    seekPosition = null
                    if (position != null && activeSeekKey == seekKey && canSeek) onSeek(position.toDouble())
                },
                valueRange = 0f..(if (progress.durationSec > 0) progress.durationSec.toFloat() else 1f),
            )
            // Таймкоды — IBM Plex Mono, как --mono в веб-издании.
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                Text(formatTime(seekPosition?.toDouble() ?: progress.positionSec), style = MaterialTheme.typography.bodySmall.copy(fontFamily = musikMono))
                Text(formatTime(progress.durationSec), style = MaterialTheme.typography.bodySmall.copy(fontFamily = musikMono))
            }

            Box(Modifier.fillMaxWidth().height(8.dp), contentAlignment = Alignment.Center) {
                if (ui.busy) LinearProgressIndicator(Modifier.fillMaxWidth())
            }
            Row(verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(16.dp)) {
                // rainedev transport: круглые tint-кнопки (.icon-btn) по краям и
                // акцентная плашка play (.icon-btn.play-btn — скруглённый прямоугольник).
                TintedIconButton(onClick = onPrevious, enabled = track != null && !ui.busy,
                    contentDescription = strings(R.string.now_playing_screen_2)) {
                    Icon(Icons.Rounded.SkipPrevious, null)
                }
                Surface(onClick = onToggle, enabled = track != null && (!ui.busy || ui.isPlaying),
                    modifier = Modifier.width(84.dp).height(64.dp),
                    shape = RoundedCornerShape(24.dp),
                    color = MaterialTheme.colorScheme.primary) {
                    Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                        Icon(if (ui.isPlaying) Icons.Rounded.Pause else Icons.Rounded.PlayArrow,
                            contentDescription = if (ui.isPlaying) strings(R.string.mini_player_1) else strings(R.string.mini_player_2),
                            tint = MaterialTheme.colorScheme.onPrimary)
                    }
                }
                TintedIconButton(onClick = onSkip, enabled = track != null && !ui.busy,
                    contentDescription = strings(R.string.mini_player_3)) {
                    Icon(Icons.Rounded.SkipNext, null)
                }
            }
            Row(horizontalArrangement = Arrangement.spacedBy(16.dp)) {
                val pending = track?.key in ui.ratingPending
                val muted = MaterialTheme.colorScheme.onSurfaceVariant
                TintedIconButton(onClick = onLike, enabled = track != null && !pending && ui.ratings[track.key] != "like",
                    contentDescription = strings(R.string.playback_service_2)) {
                    Icon(Icons.Rounded.ThumbUp, null, tint = if (ui.ratings[track?.key] == "like") MaterialTheme.colorScheme.primary else muted)
                }
                TintedIconButton(onClick = onDislike, enabled = track != null && !pending && ui.ratings[track.key] != "dislike",
                    contentDescription = strings(R.string.now_playing_screen_3)) {
                    Icon(Icons.Rounded.ThumbDown, null, tint = if (ui.ratings[track?.key] == "dislike") MaterialTheme.colorScheme.primary else muted)
                }
                FavoriteButton(track != null && track.key in ui.favorites, track != null && !favoriteBusy, onFavorite)
                TintedIconButton(onClick = onToggleRepeat, enabled = track != null,
                    contentDescription = when { ui.repeatOne -> strings(R.string.repeat_one); ui.repeatAll -> strings(R.string.repeat_all); else -> strings(R.string.now_playing_screen_8) }) {
                    Icon(if (ui.repeatOne) Icons.Rounded.RepeatOne else Icons.Rounded.Repeat, null,
                        tint = if (ui.repeatOne || ui.repeatAll) MaterialTheme.colorScheme.primary else muted)
                }
            }
            Row {
                TextButton(onClick = onLyrics, enabled = track != null) { Text(strings(R.string.main_activity_7)) }
                TextButton(onClick = onAddToPlaylist, enabled = track != null) { Text(strings(R.string.now_playing_screen_4)) }
                // Радио от трека имеет смысл только вне радио: в radio-сессии кнопки нет.
                if (ui.fixed && track != null) {
                    TextButton(onClick = onRadioFromTrack) { Text(strings(R.string.now_playing_screen_9)) }
                }
                // «Ближе»/«шире» — перестройка радио вокруг якоря; на краях шкалы кнопка гаснет.
                val anchor = ui.anchor
                if (anchor != null && anchor.kind.isNotBlank() && !ui.fixed) {
                    TextButton(onClick = { onTuneRadio("closer") }, enabled = anchor.proximity != "close") {
                        Text(strings(R.string.now_playing_screen_closer))
                    }
                    TextButton(onClick = { onTuneRadio("wider") }, enabled = anchor.proximity != "wide") {
                        Text(strings(R.string.now_playing_screen_wider))
                    }
                }
            }
            }
        }
    }

    val queue: androidx.compose.foundation.lazy.LazyListScope.() -> Unit = {
        if (ui.queue.isNotEmpty()) {
            // Тонкая полоса отделяет зону плеера от списка очереди.
            item { HorizontalDivider(Modifier.padding(horizontal = 24.dp, vertical = 8.dp)) }
            item { SectionTitle(if (ui.fixed) strings(R.string.now_playing_screen_5) else strings(R.string.now_playing_screen_6)) }
            itemsIndexed(ui.queue, key = { index, t -> "$index:${t.key}" }) { index, t ->
                val row: @Composable () -> Unit = {
                    RowCard(
                        artworkUrl = artworkUrl(t.artworkPath, 96),
                        title = t.title ?: "—",
                        subtitle = listOfNotNull(t.artist, trackWhyLabel(t)).joinToString(" · "),
                        subtitleMaxLines = Int.MAX_VALUE,
                        onLongClick = { longPressTrack = t },
                        onClick = { onJump(t.key, t.position ?: index) },
                    )
                }
                // Свайп справа налево убирает трек из очереди радио; фиксированный
                // список — это плейлист сессии, он редактируется не здесь.
                if (ui.fixed) row() else SwipeToRemoveRow(onRemove = { onRemoveQueue(index) }, content = row)
            }
        }
        if (ui.queue.isEmpty()) item { Text(strings(R.string.now_playing_screen_7), Modifier.padding(24.dp)) }
    }
    longPressTrack?.let { t ->
        TrackTargetDialog(track = t, onOpenAlbum = { onOpenAlbum(t) }, onOpenArtist = onOpenArtist,
            onDismiss = { longPressTrack = null })
    }
    BoxWithConstraints(Modifier.fillMaxSize().padding(contentPadding)) {
        if (maxWidth >= 840.dp) {
            Row(Modifier.fillMaxSize(), horizontalArrangement = Arrangement.spacedBy(24.dp)) {
                Column(Modifier.weight(1f).fillMaxHeight()) {
                    LazyColumn(Modifier.weight(1f).fillMaxWidth()) {
                        item { information() }
                    }
                    controls()
                }
                // rainedev np-side: очередь живёт в отдельной surface-панели со скруглением 32.
                Surface(Modifier.weight(1f).fillMaxHeight(), shape = MaterialTheme.shapes.extraLarge,
                    color = MaterialTheme.colorScheme.surface) {
                    LazyColumn(Modifier.fillMaxHeight(), contentPadding = PaddingValues(vertical = 24.dp), content = queue)
                }
            }
        } else {
            Column(Modifier.fillMaxSize()) {
                LazyColumn(Modifier.weight(1f).fillMaxWidth(), horizontalAlignment = Alignment.CenterHorizontally) {
                    item { information() }
                    queue()
                }
                controls()
            }
        }
    }
}
