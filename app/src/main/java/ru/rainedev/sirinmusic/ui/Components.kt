package ru.rainedev.sirinmusic.ui

import ru.rainedev.sirinmusic.R
import ru.rainedev.sirinmusic.strings
import ru.rainedev.sirinmusic.data.Track
import androidx.compose.foundation.background
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.MoreVert
import androidx.compose.material.icons.rounded.MusicNote
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.IconButton
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import coil3.compose.AsyncImage

/** Обложка трека. Размер просим у сервера параметром w, а не масштабируем 640 в списке. */
@Composable
fun Artwork(
    url: String?,
    size: Dp,
    modifier: Modifier = Modifier,
    corner: Dp = 12.dp,
    fallbackUrl: String? = null,
) {
    var photoFailed by remember(url, fallbackUrl) { mutableStateOf(false) }
    val shownUrl = if (photoFailed) fallbackUrl else url
    Surface(
        modifier = modifier.size(size),
        shape = RoundedCornerShape(corner),
        color = MaterialTheme.colorScheme.surfaceVariant,
    ) {
        Box(Modifier.fillMaxSize()) {
            Placeholder()
            if (shownUrl != null) AsyncImage(
                model = shownUrl,
                onError = { photoFailed = true },
                contentDescription = null,
                contentScale = ContentScale.Crop,
                modifier = Modifier.fillMaxSize(),
            )
        }
    }
}

@Composable
private fun Placeholder() {
    Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
        Icon(
            Icons.Rounded.MusicNote,
            contentDescription = null,
            tint = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}

@Composable
fun TwoLine(
    title: String,
    subtitle: String?,
    modifier: Modifier = Modifier,
    subtitleMaxLines: Int = 1,
) {
    Column(modifier) {
        Text(
            title,
            style = MaterialTheme.typography.bodyLarge,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
        if (!subtitle.isNullOrBlank()) {
            Text(
                subtitle,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = subtitleMaxLines,
                overflow = if (subtitleMaxLines == Int.MAX_VALUE) TextOverflow.Clip else TextOverflow.Ellipsis,
            )
        }
    }
}

@Composable
fun SectionTitle(text: String, modifier: Modifier = Modifier) {
    Text(
        text,
        style = MaterialTheme.typography.titleMedium,
        modifier = modifier.padding(horizontal = 16.dp, vertical = 8.dp),
    )
}

@Composable
fun RowCard(
    artworkUrl: String?,
    title: String,
    subtitle: String?,
    fallbackArtworkUrl: String? = null,
    subtitleMaxLines: Int = 1,
    trailing: @Composable (() -> Unit)? = null,
    onLongClick: (() -> Unit)? = null,
    onClick: () -> Unit,
) {
    val content: @Composable () -> Unit = {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Artwork(artworkUrl, 52.dp, fallbackUrl = fallbackArtworkUrl)
            TwoLine(
                title = title,
                subtitle = subtitle,
                subtitleMaxLines = subtitleMaxLines,
                modifier = Modifier
                    .weight(1f)
                    .padding(start = 12.dp),
            )
            if (trailing != null) {
                Box(contentAlignment = Alignment.CenterEnd) { trailing() }
            }
        }
    }
    // Долгое нажатие требует combinedClickable: у Surface(onClick) такой опции нет.
    // Скругление 16 — строки списка на вебе (.track-list > li) тоже скруглённые.
    if (onLongClick == null) {
        Surface(onClick = onClick, modifier = Modifier.fillMaxWidth(), shape = MaterialTheme.shapes.small,
            color = MaterialTheme.colorScheme.surface) {
            content()
        }
    } else {
        Surface(modifier = Modifier.fillMaxWidth().combinedClickable(onClick = onClick, onLongClick = onLongClick),
            shape = MaterialTheme.shapes.small, color = MaterialTheme.colorScheme.surface) {
            content()
        }
    }
}

/**
 * Меню «…» с добавлением трека в очередь: «Следующим»/«В конец очереди».
 * Ставится в trailing строк списков там, где у строки нет своего меню.
 */
@Composable
fun QueueMenuButton(enabled: Boolean = true, onEnqueue: (position: String) -> Unit) {
    var menu by remember { mutableStateOf(false) }
    Box {
        IconButton(onClick = { menu = true }, enabled = enabled) {
            Icon(Icons.Rounded.MoreVert, strings(R.string.track_row_5))
        }
        DropdownMenu(expanded = menu, onDismissRequest = { menu = false }) {
            DropdownMenuItem(text = { Text(strings(R.string.queue_menu_next)) },
                onClick = { menu = false; onEnqueue("next") })
            DropdownMenuItem(text = { Text(strings(R.string.queue_menu_end)) },
                onClick = { menu = false; onEnqueue("end") })
        }
    }
}

/**
 * Сегмент-переключатель в стиле .seg из rainedev.css: tint-подложка со скруглением 22,
 * активный сегмент — surface-плашка со скруглением 17 и акцентным текстом.
 */
@Composable
fun SegmentedToggle(
    options: List<String>,
    selected: Int,
    onSelect: (Int) -> Unit,
    modifier: Modifier = Modifier,
) {
    Row(
        modifier
            .background(MaterialTheme.colorScheme.surfaceVariant, RoundedCornerShape(22.dp))
            .padding(5.dp),
    ) {
        options.forEachIndexed { index, label ->
            val active = index == selected
            Surface(
                onClick = { onSelect(index) },
                modifier = Modifier.weight(1f),
                shape = RoundedCornerShape(17.dp),
                color = if (active) MaterialTheme.colorScheme.surface else Color.Transparent,
            ) {
                Text(
                    label,
                    modifier = Modifier.padding(horizontal = 8.dp, vertical = 10.dp),
                    textAlign = TextAlign.Center,
                    style = MaterialTheme.typography.labelLarge,
                    color = if (active) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
    }
}

/**
 * Круглая иконочная кнопка с tint-подложкой — .icon-btn из rainedev.css
 * (круг, фон --tint, без рамки; наведение — accent-контейнер).
 */
@Composable
fun TintedIconButton(
    onClick: () -> Unit,
    contentDescription: String,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    content: @Composable () -> Unit,
) {
    Surface(
        onClick = onClick,
        enabled = enabled,
        modifier = modifier.size(48.dp),
        shape = CircleShape,
        color = MaterialTheme.colorScheme.surfaceVariant,
    ) {
        Box(
            Modifier.fillMaxSize().semantics { this.contentDescription = contentDescription },
            contentAlignment = Alignment.Center,
        ) { content() }
    }
}

/**
 * Долгое нажатие на трек: переход к альбому или одному из исполнителей —
 * то же, что ссылки артиста/альбома в плеере веб-версии.
 */
@Composable
fun TrackTargetDialog(
    track: Track,
    allowAlbum: Boolean = true,
    allowArtists: Boolean = true,
    onOpenAlbum: (() -> Unit)? = null,
    onOpenArtist: (String) -> Unit,
    onDismiss: () -> Unit,
) {
    val album = track.album?.trim().orEmpty()
    val albumVisible = allowAlbum && album.isNotEmpty() && onOpenAlbum != null
    val artists = if (allowArtists) trackArtistSegments(track) else emptyList()
    if (!albumVisible && artists.isEmpty()) {
        onDismiss()
        return
    }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(track.title ?: "—") },
        text = {
            Column {
                if (albumVisible) {
                    TextButton(onClick = { onDismiss(); onOpenAlbum?.invoke() }) {
                        Text(strings(R.string.track_target_album, album))
                    }
                }
                artists.forEach { name ->
                    TextButton(onClick = { onDismiss(); onOpenArtist(name) }) {
                        Text(strings(R.string.track_target_artist, name))
                    }
                }
            }
        },
        confirmButton = { TextButton(onClick = onDismiss) { Text(strings(R.string.track_target_cancel)) } },
    )
}

fun formatTime(sec: Double): String {
    if (!sec.isFinite() || sec <= 0) return "0:00"
    val total = sec.toInt()
    return "%d:%02d".format(total / 60, total % 60)
}

@Composable
fun Spacer48() = Box(Modifier.height(48.dp))
