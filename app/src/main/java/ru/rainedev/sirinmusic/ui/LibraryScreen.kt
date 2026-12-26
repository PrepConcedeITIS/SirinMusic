package ru.rainedev.sirinmusic.ui

import ru.rainedev.sirinmusic.trackCount
import ru.rainedev.sirinmusic.R
import ru.rainedev.sirinmusic.strings
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Shuffle
import androidx.compose.material3.*
import androidx.compose.material3.pulltorefresh.PullToRefreshBox
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.Alignment
import androidx.compose.ui.unit.dp
import ru.rainedev.sirinmusic.AppState
import ru.rainedev.sirinmusic.data.Track
import ru.rainedev.sirinmusic.data.artistPhotoKey
import ru.rainedev.sirinmusic.data.filterLibrary
import ru.rainedev.sirinmusic.data.trackMatches
import ru.rainedev.sirinmusic.downloads.DownloadsState
import ru.rainedev.sirinmusic.downloads.FAVORITES_BATCH_ID
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlin.random.Random

/**
 * Библиотека с серверной постраничной загрузкой (LibraryPager) — как в веб
 * версии: q/sort/seed уходят на сервер, следующая страница грузится при
 * докрутке. Избранное — локальный список (грузится целиком). Долгое нажатие
 * на трек открывает переход к альбому/артисту.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun LibraryScreen(state: AppState, pager: LibraryPager, ratings: Map<Long, String>, ratingPending: Set<Long>, hasSession: Boolean, artworkUrl: (String?, Int) -> String?,
    onTrack: (Track) -> Unit, onArtist: (String) -> Unit, onAlbum: (String, String) -> Unit,
    onFavorite: (Long) -> Unit, onArtistFavorite: (String) -> Unit, onAlbumFavorite: (String, String) -> Unit,
    onRate: (Long, String) -> Unit, onAddToPlaylist: (Long) -> Unit, contentPadding: PaddingValues,
    favoritesOnly: Boolean = false, selectionMode: Boolean = false, onFavoriteTrack: (Track) -> Unit = onTrack,
    onRefresh: () -> Unit,
    /** «Следующим»/«В конец очереди» для трека; null — пункты меню скрыты. */
    onEnqueue: ((Track, String) -> Unit)? = null,
    /** Ручная загрузка: трек в меню и вся вкладка «Избранное» пакетом; null — скрыто. */
    downloads: DownloadsState? = null,
    onDownload: ((Track) -> Unit)? = null,
    onCancelDownload: ((Long) -> Unit)? = null,
    onDownloadFavorites: (() -> Unit)? = null,
    onCancelFavoritesDownload: (() -> Unit)? = null,
    /** Четвёртый сегмент «Скачанное»: сохранённые записи загрузок, локальный список. */
    showDownloaded: Boolean = false,
    /** «В случайном порядке» в «Скачанном»: получает перемешанный показанный список. null — кнопка скрыта. */
    onPlayShuffled: ((List<Track>) -> Unit)? = null) {
    var tab by rememberSaveable { mutableIntStateOf(0) }
    val downloadedTab = showDownloaded && tab == 3
    var query by rememberSaveable { mutableStateOf("") }
    var favoritesFilter by rememberSaveable { mutableStateOf(favoritesOnly) }
    var sortKey by rememberSaveable { mutableStateOf("") }
    var sortMenu by remember { mutableStateOf(false) }
    var randomSeed by rememberSaveable { mutableLongStateOf(0L) }
    var longPressTrack by remember { mutableStateOf<Track?>(null) }
    val page by pager.state.collectAsStateWithLifecycle()
    val refreshScope = rememberCoroutineScope()
    val gridState = rememberLazyGridState()

    // Ключи совпадают с серверными sort-параметрами (/api/library, /api/artists,
    // /api/albums) и с catalogSortOptions веб-версии; "random" — стабильный shuffle по seed.
    val sortOptions: List<Pair<String, String>> = if (selectionMode || favoritesFilter) emptyList() else when (tab) {
        1 -> listOf("name" to strings(R.string.sort_by_name), "tracks" to strings(R.string.sort_most_tracks),
            "random" to strings(R.string.sort_random))
        2 -> listOf("album" to strings(R.string.sort_by_album), "artist" to strings(R.string.sort_by_artist),
            "tracks" to strings(R.string.sort_by_track_count), "random" to strings(R.string.sort_random))
        3 -> emptyList()
        else -> listOf("artist" to strings(R.string.sort_by_artist), "title" to strings(R.string.sort_by_title),
            "album" to strings(R.string.sort_by_album), "plays" to strings(R.string.sort_by_plays),
            "stale" to strings(R.string.sort_by_stale), "never" to strings(R.string.sort_by_never),
            "random" to strings(R.string.sort_random))
    }
    val activeSort = sortOptions.firstOrNull { it.first == sortKey }?.first ?: sortOptions.firstOrNull()?.first.orEmpty()
    val useServer = !favoritesFilter && !downloadedTab
    // Поиск на сервере с задержкой, как в веб-версии; в случайном режиме поиск выключен.
    val debouncedQuery by produceState(initialValue = query.trim(), query) {
        delay(200)
        value = query.trim()
    }
    val effectiveQuery = if (activeSort == "random") "" else debouncedQuery

    LaunchedEffect(tab, effectiveQuery, activeSort, randomSeed, useServer) {
        if (!useServer) return@LaunchedEffect
        pager.load(tab, effectiveQuery, activeSort, randomSeed, append = false)
    }
    // Подгрузка следующей страницы при докрутке (как «Показать ещё» на вебе, только автоматически).
    LaunchedEffect(gridState, useServer) {
        if (!useServer) return@LaunchedEffect
        snapshotFlow { gridState.layoutInfo.visibleItemsInfo.lastOrNull()?.index ?: -1 }
            .collect { last ->
                val shown = pager.currentCount()
                if (shown > 0 && last >= shown - 12 && pager.canLoadMore()) pager.loadMore()
            }
    }

    val favoriteIds = remember(state.favorites) { state.favorites.map { it.key }.toSet() }
    val needle = query.trim()
    // Избранное и скачанное — локальная фильтрация уже загруженных списков.
    val shownTracks = if (downloadedTab) {
        remember(state.downloadedTracks, needle) { filterLibrary(state.downloadedTracks, needle, ::trackMatches) }
    } else if (favoritesFilter) {
        remember(state.favorites, needle) { filterLibrary(state.favorites, needle, ::trackMatches) }
    } else page.tracks
    val shownArtists = if (favoritesFilter) {
        remember(state.favoriteArtistRows, needle) {
            filterLibrary(state.favoriteArtistRows, needle) { item, q -> item.artist.contains(q, ignoreCase = true) }
        }
    } else page.artists
    val shownAlbums = if (favoritesFilter) {
        remember(state.favoriteAlbumRows, needle) {
            filterLibrary(state.favoriteAlbumRows, needle) { item, q ->
                item.album.contains(q, ignoreCase = true) || item.artist.contains(q, ignoreCase = true) }
        }
    } else page.albums

    PullToRefreshBox(isRefreshing = state.libraryLoading || (useServer && page.loading),
        onRefresh = { if (useServer) refreshScope.launch { pager.reload() }; onRefresh() },
        modifier = Modifier.fillMaxSize().padding(top = contentPadding.calculateTopPadding())) {
    Column(Modifier.fillMaxSize()) {
        // .rd-search с веба: поле поиска с крупным скруглением 28.
        OutlinedTextField(value = query, onValueChange = { query = it }, label = { Text(strings(R.string.library_screen_1)) },
            singleLine = true, enabled = activeSort != "random", shape = RoundedCornerShape(28.dp),
            modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp))
        Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp), verticalAlignment = Alignment.CenterVertically) {
            // .mood-chip с веба: контурная акцентная пилюля, активная — залитая акцентом.
            if (!favoritesOnly && !downloadedTab) FilterChip(selected = favoritesFilter, onClick = { favoritesFilter = !favoritesFilter },
                colors = FilterChipDefaults.filterChipColors(
                    labelColor = MaterialTheme.colorScheme.primary,
                    selectedLabelColor = MaterialTheme.colorScheme.onPrimary,
                    selectedContainerColor = MaterialTheme.colorScheme.primary,
                    selectedLeadingIconColor = MaterialTheme.colorScheme.onPrimary,
                ),
                label = { Text(strings(R.string.main_activity_8)) })
            // Пакетная загрузка избранного: на экране «Избранное» и при фильтре по избранному.
            if (tab == 0 && favoritesFilter && onDownloadFavorites != null) {
                if (!favoritesOnly) Spacer(Modifier.width(8.dp))
                DownloadBatchButton(
                    batch = downloads?.batches?.get(FAVORITES_BATCH_ID),
                    active = downloads?.active,
                    idleLabel = strings(R.string.downloads_all),
                    enabled = state.favorites.any { it.ready && it.key > 0 },
                    onStart = onDownloadFavorites,
                    onCancel = { onCancelFavoritesDownload?.invoke() },
                )
            }
            // «Скачанное»: показанный список перемешивается локально — фиксированная
            // очередь в случайном порядке; офлайн играет из кеша.
            if (downloadedTab && onPlayShuffled != null && shownTracks.isNotEmpty()) {
                OutlinedButton(onClick = { onPlayShuffled(shownTracks.shuffled()) }) {
                    Icon(Icons.Rounded.Shuffle, null)
                    Text(strings(R.string.downloads_shuffle))
                }
            }
            if (sortOptions.isNotEmpty()) {
                Spacer(Modifier.weight(1f))
                Box {
                    TextButton(onClick = { sortMenu = true }) {
                        Text(sortOptions.firstOrNull { it.first == activeSort }?.second.orEmpty())
                        Text(" ▾")
                    }
                    DropdownMenu(expanded = sortMenu, onDismissRequest = { sortMenu = false }) {
                        sortOptions.forEach { (key, label) ->
                            DropdownMenuItem(text = { Text(label) },
                                trailingIcon = { if (key == activeSort) Text("✓") },
                                onClick = {
                                    sortMenu = false
                                    // Новый seed при входе в случайный режим — как libRandomSeed на вебе.
                                    if (key == "random" && activeSort != "random") randomSeed = Random.nextLong()
                                    sortKey = key
                                })
                        }
                    }
                }
            }
        }
        if (selectionMode) Text(strings(R.string.library_screen_2), modifier = Modifier.padding(16.dp))
        // .seg с веба: сегмент-переключатель вместо табов.
        SegmentedToggle(
            options = if (selectionMode) listOf(strings(R.string.library_screen_3)) else listOf(
                strings(R.string.library_screen_3), strings(R.string.library_screen_4), strings(R.string.library_screen_5)) +
                if (showDownloaded) listOf(strings(R.string.library_downloaded)) else emptyList(),
            selected = tab, onSelect = { tab = it },
            modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 4.dp),
        )
        if (useServer && page.total > 0) {
            Text(strings(R.string.library_screen_count, pager.currentCount(), page.total),
                style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(horizontal = 16.dp, vertical = 4.dp))
        }
        if (useServer && page.loading) LinearProgressIndicator(Modifier.fillMaxWidth())
        LazyVerticalGrid(state = gridState, columns = GridCells.Adaptive(360.dp), modifier = Modifier.weight(1f),
            contentPadding = PaddingValues(bottom = contentPadding.calculateBottomPadding())) {
            val empty = when (tab) { 0, 3 -> shownTracks.isEmpty(); 1 -> shownArtists.isEmpty(); else -> shownAlbums.isEmpty() }
            if (empty && !(useServer && page.loading)) item(span = { GridItemSpan(maxLineSpan) }) {
                EmptyState(
                    if (downloadedTab) strings(R.string.library_downloaded_empty)
                    else if (favoritesFilter) strings(R.string.library_screen_6) else strings(R.string.library_screen_7),
                    if (downloadedTab) strings(R.string.library_downloaded_hint) else strings(R.string.library_screen_8))
            }
            if (!favoritesFilter && !downloadedTab && page.error != null && empty) item(span = { GridItemSpan(maxLineSpan) }) {
                Column(Modifier.padding(16.dp)) {
                    Text(page.error.orEmpty(), color = MaterialTheme.colorScheme.error,
                        style = MaterialTheme.typography.bodyMedium)
                    TextButton(onClick = { refreshScope.launch { pager.reload() } }) { Text(strings(R.string.lyrics_screen_8)) }
                }
            }
            when (tab) {
                0, 3 -> items(shownTracks, key = { it.key }, span = { GridItemSpan(maxLineSpan) }) { t ->
                    TrackRow(t, artworkUrl, t.key in favoriteIds, ratings[t.key], "favorite:${t.key}" in state.busy,
                        hasSession && t.key !in ratingPending,
                        { if (favoritesFilter && !selectionMode && !downloadedTab) onFavoriteTrack(t) else onTrack(t) },
                        { onFavorite(t.key) }, { onRate(t.key, it) }, { onAddToPlaylist(t.key) },
                        onLongPress = if (selectionMode) null else { { longPressTrack = t } },
                        onEnqueue = onEnqueue?.let { handler -> { position -> handler(t, position) } },
                        downloads = downloads,
                        onDownload = onDownload?.let { handler -> { handler(t) } },
                        onCancelDownload = onCancelDownload?.let { handler -> { handler(t.key) } })
                }
                1 -> items(shownArtists, key = { it.artist }) { a ->
                    val cover = artworkUrl(a.artwork ?: a.coverTrackId?.let { "/api/artwork/$it" }, 96)
                    val photo = artworkUrl(state.artistPhotos[artistPhotoKey(a.artist)], 96)
                    RowCard(photo ?: cover, a.artist, trackCount(a.tracks), fallbackArtworkUrl = cover,
                        trailing = { FavoriteButton(a.artist in state.favoriteArtists, "artist:${a.artist}" !in state.busy) { onArtistFavorite(a.artist) } },
                        onClick = { onArtist(a.artist) })
                }
                else -> items(shownAlbums, key = { "${it.artist.length}:${it.artist}${it.album}" }) { a ->
                    RowCard(artworkUrl(a.artwork ?: a.coverTrackId?.let { "/api/artwork/$it" }, 96), a.album, strings(R.string.library_screen_9, a.artist, trackCount(a.tracks)),
                        trailing = { FavoriteButton((a.artist to a.album) in state.favoriteAlbums, "album:${a.artist}/${a.album}" in state.busy) { onAlbumFavorite(a.artist, a.album) } },
                        onClick = { onAlbum(a.artist, a.album) })
                }
            }
            if (useServer && page.loadingMore) item(span = { GridItemSpan(maxLineSpan) }) {
                LinearProgressIndicator(Modifier.fillMaxWidth().padding(16.dp))
            }
        }
    }
    }
    longPressTrack?.let { t ->
        TrackTargetDialog(
            track = t,
            onOpenAlbum = { onAlbum(albumOwnerOf(t), t.album?.trim().orEmpty()) },
            onOpenArtist = onArtist,
            onDismiss = { longPressTrack = null },
        )
    }
}

@Composable
fun EmptyState(title: String, description: String) {
    Column(Modifier.fillMaxWidth().padding(24.dp)) {
        Text(title, style = MaterialTheme.typography.titleMedium)
        Text(description, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.padding(top = 8.dp))
    }
}
