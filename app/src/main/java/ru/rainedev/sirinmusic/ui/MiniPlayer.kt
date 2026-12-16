package ru.rainedev.sirinmusic.ui

import ru.rainedev.sirinmusic.R
import ru.rainedev.sirinmusic.strings
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Pause
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.SkipNext
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import ru.rainedev.sirinmusic.playback.PlayerUi
import ru.rainedev.sirinmusic.playback.PlaybackProgress

/**
 * Мини-плеер над нижней навигацией в стиле rainedev: контейнер surface-strong,
 * обложка со скруглением 16, кнопка play — accent-плашка 48×48 со скруглением 18.
 */
@Composable
fun MiniPlayer(
    ui: PlayerUi,
    progress: PlaybackProgress,
    artworkUrl: (String?, Int) -> String?,
    onOpen: () -> Unit,
    onToggle: () -> Unit,
    onSkip: () -> Unit,
) {
    val track = ui.current ?: return
    Surface(color = MaterialTheme.colorScheme.surfaceContainerHigh, shape = RoundedCornerShape(topStart = 28.dp, topEnd = 28.dp)) {
        androidx.compose.foundation.layout.Column {
            if (progress.durationSec > 0) {
                val bar = progress
                LinearProgressIndicator(
                    progress = { (bar.positionSec / bar.durationSec).toFloat().coerceIn(0f, 1f) },
                    modifier = Modifier.fillMaxWidth(),
                )
            }
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 12.dp, vertical = 10.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Surface(onClick = onOpen, modifier = Modifier.weight(1f), color = androidx.compose.ui.graphics.Color.Transparent) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Artwork(artworkUrl(track.artworkPath, 96), 48.dp, corner = 16.dp)
                        TwoLine(
                            title = track.title ?: "—",
                            subtitle = track.artist,
                            modifier = Modifier
                                .padding(start = 10.dp)
                                .weight(1f),
                        )
                    }
                }
                Surface(
                    onClick = onToggle, enabled = !ui.busy || ui.isPlaying,
                    modifier = Modifier.padding(start = 8.dp).size(48.dp),
                    shape = RoundedCornerShape(18.dp),
                    color = if (!ui.busy || ui.isPlaying) MaterialTheme.colorScheme.primary
                        else MaterialTheme.colorScheme.surfaceContainerHighest,
                ) {
                    Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                        Icon(
                            if (ui.isPlaying) Icons.Rounded.Pause else Icons.Rounded.PlayArrow,
                            contentDescription = if (ui.isPlaying) strings(R.string.mini_player_1) else strings(R.string.mini_player_2),
                            tint = if (!ui.busy || ui.isPlaying) MaterialTheme.colorScheme.onPrimary
                                else MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
                IconButton(onClick = onSkip, enabled = !ui.busy) {
                    Icon(Icons.Rounded.SkipNext, contentDescription = strings(R.string.mini_player_3),
                        tint = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }
        }
    }
}
