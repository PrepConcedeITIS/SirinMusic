package ru.rainedev.sirinmusic.ui

import ru.rainedev.sirinmusic.trackCount
import ru.rainedev.sirinmusic.R
import ru.rainedev.sirinmusic.strings
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import ru.rainedev.sirinmusic.AppState
import ru.rainedev.sirinmusic.data.MixTracks
import ru.rainedev.sirinmusic.data.MusikApi
import ru.rainedev.sirinmusic.data.Track
import ru.rainedev.sirinmusic.downloads.DownloadsState

/**
 * Страница подборки (микса): открывается тапом по карточке на главной, как
 * страница альбома, — со списком треков, «Слушать всё» и обычным меню трека
 * (избранное, оценка, плейлист, очередь). Запуск воспроизведения — только
 * по явной кнопке или тапу по треку.
 */
@Composable
fun MixScreen(
    kind: String,
    state: AppState,
    api: MusikApi,
    ratings: Map<Long, String>,
    ratingPending: Set<Long>,
    hasSession: Boolean,
    artworkUrl: (String?, Int) -> String?,
    onPlay: (List<Track>, Int) -> Unit,
    onFavoriteTrack: (Long) -> Unit,
    onRate: (Long, String) -> Unit,
    onAddTrack: (Long) -> Unit,
    onEnqueue: ((Track, String) -> Unit)?,
    contentPadding: PaddingValues,
    /** Ручная загрузка треков в кеш музыки; onDownload == null — скрыто. */
    downloads: DownloadsState? = null,
    onDownload: ((Track) -> Unit)? = null,
    onCancelDownload: ((Long) -> Unit)? = null,
) {
    var mix by remember(kind, api) { mutableStateOf<MixTracks?>(null) }
    LaunchedEffect(kind, api) {
        mix = null
        mix = runCatching { api.mixTracks(kind) }.getOrNull()
    }
    val trackList = mix?.tracks.orEmpty()
    val favoriteIds = remember(state.favorites) { state.favorites.map { it.key }.toSet() }
    val cover = trackList.firstOrNull { it.ready }?.artworkPath
    if (mix == null) {
        LinearProgressIndicator(Modifier.fillMaxWidth().padding(contentPadding))
        return
    }
    LazyColumn(Modifier.fillMaxSize().padding(contentPadding), contentPadding = PaddingValues(bottom = 24.dp)) {
        item {
            // Шапка как .lib-artist-head на вебе: обложка, имя, «Слушать всё».
            Surface(Modifier.fillMaxWidth().padding(16.dp), shape = MaterialTheme.shapes.large,
                color = MaterialTheme.colorScheme.surface) {
                Column(Modifier.fillMaxWidth().padding(16.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Artwork(artworkUrl(cover, 256), 96.dp)
                        Column(Modifier.weight(1f).padding(start = 12.dp)) {
                            Text(mix?.name?.takeIf { it.isNotBlank() } ?: kind,
                                style = MaterialTheme.typography.headlineSmall)
                            Text(trackCount(trackList.size), style = MaterialTheme.typography.bodyMedium,
                                color = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                    }
                    FlowRow(Modifier.fillMaxWidth().padding(top = 8.dp),
                        horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        FilledTonalButton(onClick = { onPlay(trackList, 0) }, enabled = trackList.any { it.ready }) {
                            Icon(Icons.Rounded.PlayArrow, null); Text(strings(R.string.entity_screen_listen_all))
                        }
                    }
                }
            }
        }
        EntityTrackList(trackList, strings(R.string.mix_screen_empty), favoriteIds, state.busy,
            ratings, ratingPending, hasSession, artworkUrl, onPlay, onFavoriteTrack, onRate, onAddTrack,
            onEnqueue = onEnqueue,
            downloads = downloads, onDownload = onDownload, onCancelDownload = onCancelDownload)
    }
}
