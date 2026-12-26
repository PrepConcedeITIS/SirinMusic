package ru.rainedev.sirinmusic.ui

import ru.rainedev.sirinmusic.R
import ru.rainedev.sirinmusic.albumCount
import ru.rainedev.sirinmusic.collectionCount
import ru.rainedev.sirinmusic.strings
import ru.rainedev.sirinmusic.trackCount
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.FlowRowScope
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.QueueMusic
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.Radio
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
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
import ru.rainedev.sirinmusic.data.AlbumRow
import ru.rainedev.sirinmusic.data.MusikApi
import ru.rainedev.sirinmusic.data.Track
import ru.rainedev.sirinmusic.data.artistPhotoKey
import ru.rainedev.sirinmusic.downloads.DownloadsState
import ru.rainedev.sirinmusic.downloads.albumBatchId

/**
 * Страницы артиста и альбома — поведение веб-версии: тап по плитке ОТКРЫВАЕТ
 * страницу, воспроизведение начинается только по явной кнопке или тапу по треку
 * (тогда очередь строится из показанного списка, как playFixed с track_ids).
 * Треки и альбомы приходят с сервера (/api/library?artist=&album=,
 * /api/albums?artist=) — тот же фильтр, что и у веб-страниц.
 */

/** Разделение строки исполнителей на сегменты — как ARTIST_SEP_RE веб-версии. */
private val ARTIST_SEP_RE = Regex("""\s*[/;]\s*|\s+(?:feat\.?|ft\.?)\s+""", RegexOption.IGNORE_CASE)

internal fun splitArtists(artist: String?): List<String> {
    val whole = artist?.trim().orEmpty()
    if (whole.isEmpty()) return emptyList()
    val parts = whole.split(ARTIST_SEP_RE).map { it.trim() }.filter { it.isNotEmpty() }
    if (parts.size < 2) return listOf(whole)
    return parts.distinctBy { it.lowercase() }
}

/** Исполнители трека: разобранные сегменты сервера, иначе — разборанная строка. */
internal fun trackArtistSegments(track: Track): List<String> =
    track.artists.map { it.trim() }.filter { it.isNotEmpty() }.ifEmpty { splitArtists(track.artist) }

/** Кем трек числится за альбомом: album_artist, иначе первый сегмент, иначе artist (index.AlbumOwner). */
internal fun albumOwnerOf(track: Track): String =
    track.albumArtist?.trim()?.takeIf { it.isNotEmpty() }
        ?: track.artists.firstOrNull { it.isNotBlank() }?.trim()
        ?: track.artist?.trim().orEmpty()

@Composable
internal fun EntityHeader(
    coverUrl: String?,
    title: String,
    subtitle: String,
    meta: String,
    isFavorite: Boolean,
    favoriteBusy: Boolean,
    onFavorite: () -> Unit,
    actions: @Composable FlowRowScope.() -> Unit,
) {
    // rainedev .lib-artist-head: заголовок страницы живёт в surface-панели со скруглением 24.
    Surface(Modifier.fillMaxWidth().padding(16.dp), shape = MaterialTheme.shapes.large,
        color = MaterialTheme.colorScheme.surface) {
        Column(Modifier.fillMaxWidth()) {
            Row(Modifier.fillMaxWidth().padding(start = 16.dp, end = 16.dp, top = 16.dp), verticalAlignment = Alignment.CenterVertically) {
                Artwork(coverUrl, 96.dp)
                Column(Modifier.weight(1f).padding(start = 12.dp)) {
                    Text(title, style = MaterialTheme.typography.headlineSmall)
                    if (subtitle.isNotBlank()) Text(subtitle, style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant)
                    if (meta.isNotBlank()) Text(meta, style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
                FavoriteButton(isFavorite, !favoriteBusy, onFavorite)
            }
            FlowRow(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp), content = actions)
        }
    }
}

/**
 * Список треков страницы. Тап по треку строит фиксированную очередь из ЭТОГО
 * списка с нажатого трека; долгое нажатие открывает переход к альбому/артисту.
 */
internal fun LazyListScope.EntityTrackList(
    tracks: List<Track>,
    emptyText: String,
    favoriteIds: Set<Long>,
    busy: Set<String>,
    ratings: Map<Long, String>,
    ratingPending: Set<Long>,
    ratingEnabled: Boolean,
    artworkUrl: (String?, Int) -> String?,
    onTrack: (List<Track>, Int) -> Unit,
    onFavorite: (Long) -> Unit,
    onRate: (Long, String) -> Unit,
    onAddTrack: (Long) -> Unit,
    onLongPress: ((Track) -> Unit)? = null,
    /** «Следующим»/«В конец очереди» для трека; null — пункты меню скрыты. */
    onEnqueue: ((Track, String) -> Unit)? = null,
    /** Ручная загрузка трека в кеш музыки; onDownload == null — пункт меню скрыт. */
    downloads: DownloadsState? = null,
    onDownload: ((Track) -> Unit)? = null,
    onCancelDownload: ((Long) -> Unit)? = null,
) {
    if (tracks.isEmpty()) {
        item {
            Text(emptyText, modifier = Modifier.padding(24.dp), color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        return
    }
    itemsIndexed(tracks) { index, t ->
        TrackRow(t, artworkUrl, t.key in favoriteIds, ratings[t.key], "favorite:${t.key}" in busy,
            ratingEnabled && t.key !in ratingPending,
            { onTrack(tracks, index) }, { onFavorite(t.key) }, { onRate(t.key, it) }, { onAddTrack(t.key) },
            onLongPress = onLongPress?.let { handler -> { handler(t) } },
            onEnqueue = onEnqueue?.let { handler -> { position -> handler(t, position) } },
            downloads = downloads,
            onDownload = onDownload?.let { handler -> { handler(t) } },
            onCancelDownload = onCancelDownload?.let { handler -> { handler(t.key) } })
    }
}

/** Полка альбомов карточки артиста («Альбомы» / «Сборники»): клик по карточке открывает страницу альбома, как на вебе. */
private fun LazyListScope.ArtistAlbumShelf(
    albums: List<AlbumRow>,
    artworkUrl: (String?, Int) -> String?,
    onOpenAlbum: (String, String) -> Unit,
) {
    item {
        LazyRow(contentPadding = PaddingValues(horizontal = 16.dp), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            items(albums, key = { "${it.artist}:${it.album}" }) { album ->
                Surface(onClick = { onOpenAlbum(album.artist, album.album) },
                    color = MaterialTheme.colorScheme.surface,
                    modifier = Modifier.width(140.dp)) {
                    Column(Modifier.padding(8.dp)) {
                        Artwork(artworkUrl(album.artwork ?: album.coverTrackId?.let { "/api/artwork/$it" }, 256), 124.dp)
                        Text(album.album, style = MaterialTheme.typography.titleSmall, maxLines = 2)
                        Text(trackCount(album.tracks), style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                }
            }
        }
    }
}

@Composable
fun ArtistScreen(
    artist: String,
    state: AppState,
    api: MusikApi,
    ratings: Map<Long, String>,
    ratingPending: Set<Long>,
    hasSession: Boolean,
    artworkUrl: (String?, Int) -> String?,
    onPlayAll: (List<Track>) -> Unit,
    onRadio: () -> Unit,
    onAddToPlaylist: (List<Long>) -> Unit,
    onFavorite: () -> Unit,
    onOpenAlbum: (String, String) -> Unit,
    onTrack: (List<Track>, Int) -> Unit,
    onFavoriteTrack: (Long) -> Unit,
    onRate: (Long, String) -> Unit,
    onAddTrack: (Long) -> Unit,
    contentPadding: PaddingValues,
    onEnqueue: ((Track, String) -> Unit)? = null,
    /** Ручная загрузка треков в кеш музыки; onDownload == null — скрыто. */
    downloads: DownloadsState? = null,
    onDownload: ((Track) -> Unit)? = null,
    onCancelDownload: ((Long) -> Unit)? = null,
) {
    // Серверные страницы, как на вебе: /api/library?artist= и /api/albums?artist=
    // (две полки: альбомы артиста и «Сборники» — kind=collections).
    var tracks by remember(artist, api) { mutableStateOf<List<Track>?>(null) }
    var albums by remember(artist, api) { mutableStateOf<List<AlbumRow>?>(null) }
    var collections by remember(artist, api) { mutableStateOf<List<AlbumRow>?>(null) }
    var longPressTrack by remember { mutableStateOf<Track?>(null) }
    LaunchedEffect(artist, api) {
        tracks = null
        albums = null
        collections = null
        tracks = runCatching { api.libraryPage(artist = artist, limit = 2000).tracks }.getOrDefault(emptyList())
        albums = runCatching { api.albumsPage(artist = artist, limit = 200).albums }.getOrDefault(emptyList())
        collections = runCatching { api.albumsPage(artist = artist, kind = "collections", limit = 200).albums }.getOrDefault(emptyList())
    }
    val trackList = tracks.orEmpty()
    val albumList = albums.orEmpty()
    val collectionList = collections.orEmpty()
    val favoriteIds = remember(state.favorites) { state.favorites.map { it.key }.toSet() }
    val photo = state.artistPhotos[artistPhotoKey(artist)]
    val cover = photo ?: albumList.firstNotNullOfOrNull { it.artwork } ?: trackList.firstOrNull { it.ready }?.artworkPath
    val meta = buildString {
        append(trackCount(trackList.size))
        if (albumList.isNotEmpty()) append(" · ").append(albumCount(albumList.size))
        if (collectionList.isNotEmpty()) append(" · ").append(collectionCount(collectionList.size))
    }
    if (tracks == null) {
        LinearProgressIndicator(Modifier.fillMaxWidth().padding(contentPadding))
        return
    }
    LazyColumn(Modifier.fillMaxSize().padding(contentPadding), contentPadding = PaddingValues(bottom = 24.dp)) {
        item {
            EntityHeader(
                coverUrl = artworkUrl(cover, 256),
                title = artist,
                subtitle = "",
                meta = meta,
                isFavorite = artist in state.favoriteArtists,
                favoriteBusy = "artist:$artist" in state.busy,
                onFavorite = onFavorite,
            ) {
                FilledTonalButton(onClick = { onPlayAll(trackList) }, enabled = trackList.any { it.ready }) {
                    Icon(Icons.Rounded.PlayArrow, null); Text(strings(R.string.entity_screen_listen_all))
                }
                OutlinedButton(onClick = onRadio) {
                    Icon(Icons.Rounded.Radio, null); Text(strings(R.string.entity_screen_radio))
                }
                OutlinedButton(onClick = { onAddToPlaylist(trackList.map { it.key }) }, enabled = trackList.any { it.ready }) {
                    Icon(Icons.AutoMirrored.Rounded.QueueMusic, null); Text(strings(R.string.entity_screen_to_playlist))
                }
            }
        }
        if (albumList.isNotEmpty()) {
            item { SectionTitle(strings(R.string.entity_screen_albums)) }
            ArtistAlbumShelf(albumList, artworkUrl, onOpenAlbum)
        }
        if (collectionList.isNotEmpty()) {
            item { SectionTitle(strings(R.string.entity_screen_collections)) }
            ArtistAlbumShelf(collectionList, artworkUrl, onOpenAlbum)
        }
        EntityTrackList(trackList, strings(R.string.entity_screen_no_artist_tracks), favoriteIds, state.busy,
            ratings, ratingPending, hasSession, artworkUrl, onTrack, onFavoriteTrack, onRate, onAddTrack,
            onLongPress = { longPressTrack = it }, onEnqueue = onEnqueue,
            downloads = downloads, onDownload = onDownload, onCancelDownload = onCancelDownload)
    }
    longPressTrack?.let { t ->
        TrackTargetDialog(track = t, allowAlbum = true, allowArtists = false,
            onOpenAlbum = { onOpenAlbum(albumOwnerOf(t), t.album?.trim().orEmpty()) },
            onOpenArtist = {},
            onDismiss = { longPressTrack = null })
    }
}

@Composable
fun AlbumScreen(
    albumArtist: String,
    albumName: String,
    state: AppState,
    api: MusikApi,
    ratings: Map<Long, String>,
    ratingPending: Set<Long>,
    hasSession: Boolean,
    artworkUrl: (String?, Int) -> String?,
    onPlayAll: (List<Track>) -> Unit,
    onRadio: () -> Unit,
    onAddToPlaylist: (List<Long>) -> Unit,
    onQueue: (String) -> Unit,
    onFavorite: () -> Unit,
    onOpenArtist: (String) -> Unit,
    onTrack: (List<Track>, Int) -> Unit,
    onFavoriteTrack: (Long) -> Unit,
    onRate: (Long, String) -> Unit,
    onAddTrack: (Long) -> Unit,
    contentPadding: PaddingValues,
    onEnqueue: ((Track, String) -> Unit)? = null,
    /** Ручная загрузка: трек в меню, альбом пакетом; onDownloadAlbum == null — скрыто. */
    downloads: DownloadsState? = null,
    onDownload: ((Track) -> Unit)? = null,
    onCancelDownload: ((Long) -> Unit)? = null,
    onDownloadAlbum: ((List<Track>) -> Unit)? = null,
    onCancelAlbumDownload: (() -> Unit)? = null,
) {
    // Серверный трек-лист альбома — тот же /api/library?artist=&album+, что у веб-страницы.
    var tracks by remember(albumArtist, albumName, api) { mutableStateOf<List<Track>?>(null) }
    var longPressTrack by remember { mutableStateOf<Track?>(null) }
    LaunchedEffect(albumArtist, albumName, api) {
        tracks = null
        tracks = runCatching { api.libraryPage(artist = albumArtist, album = albumName, limit = 2000).tracks }
            .getOrDefault(emptyList())
    }
    val trackList = tracks.orEmpty()
    val favoriteIds = remember(state.favorites) { state.favorites.map { it.key }.toSet() }
    val cover = trackList.firstOrNull { it.ready }?.artworkPath
    if (tracks == null) {
        LinearProgressIndicator(Modifier.fillMaxWidth().padding(contentPadding))
        return
    }
    LazyColumn(Modifier.fillMaxSize().padding(contentPadding), contentPadding = PaddingValues(bottom = 24.dp)) {
        item {
            EntityHeader(
                coverUrl = artworkUrl(cover, 256),
                title = albumName,
                subtitle = albumArtist.ifBlank { strings(R.string.entity_screen_various) },
                meta = trackCount(trackList.size),
                isFavorite = (albumArtist to albumName) in state.favoriteAlbums,
                favoriteBusy = "album:$albumArtist/$albumName" in state.busy,
                onFavorite = onFavorite,
            ) {
                FilledTonalButton(onClick = { onPlayAll(trackList) }, enabled = trackList.any { it.ready }) {
                    Icon(Icons.Rounded.PlayArrow, null); Text(strings(R.string.entity_screen_listen_all))
                }
                OutlinedButton(onClick = onRadio) {
                    Icon(Icons.Rounded.Radio, null); Text(strings(R.string.entity_screen_radio))
                }
                OutlinedButton(onClick = { onAddToPlaylist(trackList.map { it.key }) }, enabled = trackList.any { it.ready }) {
                    Icon(Icons.AutoMirrored.Rounded.QueueMusic, null); Text(strings(R.string.entity_screen_to_playlist))
                }
                // «Следующим»/«В конец» — как data-album-q на веб-странице альбома.
                OutlinedButton(onClick = { onQueue("next") }, enabled = hasSession) { Text(strings(R.string.entity_screen_play_next)) }
                OutlinedButton(onClick = { onQueue("end") }, enabled = hasSession) { Text(strings(R.string.entity_screen_queue_end)) }
                if (onDownloadAlbum != null) {
                    DownloadBatchButton(
                        batch = downloads?.batches?.get(albumBatchId(albumArtist, albumName)),
                        active = downloads?.active,
                        idleLabel = strings(R.string.downloads_album),
                        enabled = trackList.any { it.ready && it.key > 0 },
                        onStart = { onDownloadAlbum(trackList) },
                        onCancel = { onCancelAlbumDownload?.invoke() },
                    )
                }
            }
        }
        EntityTrackList(trackList, strings(R.string.entity_screen_no_album_tracks), favoriteIds, state.busy,
            ratings, ratingPending, hasSession, artworkUrl, onTrack, onFavoriteTrack, onRate, onAddTrack,
            onLongPress = { longPressTrack = it }, onEnqueue = onEnqueue,
            downloads = downloads, onDownload = onDownload, onCancelDownload = onCancelDownload)
    }
    longPressTrack?.let { t ->
        TrackTargetDialog(track = t, allowAlbum = false, allowArtists = true,
            onOpenAlbum = null,
            onOpenArtist = onOpenArtist,
            onDismiss = { longPressTrack = null })
    }
}
