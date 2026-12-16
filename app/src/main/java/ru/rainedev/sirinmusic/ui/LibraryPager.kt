package ru.rainedev.sirinmusic.ui

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import ru.rainedev.sirinmusic.data.AlbumRow
import ru.rainedev.sirinmusic.data.ArtistRow
import ru.rainedev.sirinmusic.data.LibraryPage
import ru.rainedev.sirinmusic.data.MusikApi
import ru.rainedev.sirinmusic.data.Track

internal data class LibraryPageState(
    val tracks: List<Track> = emptyList(),
    val artists: List<ArtistRow> = emptyList(),
    val albums: List<AlbumRow> = emptyList(),
    val total: Int = 0,
    val loading: Boolean = false,
    val loadingMore: Boolean = false,
    val error: String? = null,
)

/**
 * Серверная постраничная загрузка библиотеки — как libFetch веб-версии:
 * одна страница за раз (q/sort/seed/offset), следующая — при докрутке списка.
 * Вкладки переключают источник: /api/library, /api/artists, /api/albums.
 * Избранное не пагинируется — список избранного грузится целиком.
 */
internal class LibraryPager(private val api: MusikApi, private val pageSize: Int = 100) {
    private val _state = MutableStateFlow(LibraryPageState())
    val state: StateFlow<LibraryPageState> = _state.asStateFlow()

    private var generation = 0
    private var loaded = 0
    private var lastTab = 0
    private var lastQuery = ""
    private var lastSort = ""
    private var lastSeed = 0L

    fun canLoadMore(): Boolean =
        !_state.value.loading && !_state.value.loadingMore && loaded > 0 && loaded < _state.value.total

    /** Сколько строк текущей вкладки уже загружено — для триггера подгрузки при скролле. */
    fun currentCount(): Int = when (lastTab) {
        1 -> _state.value.artists.size
        2 -> _state.value.albums.size
        else -> _state.value.tracks.size
    }

    suspend fun load(tab: Int, q: String, sort: String, seed: Long, append: Boolean = false) {
        val gen = ++generation
        lastTab = tab; lastQuery = q; lastSort = sort; lastSeed = seed
        val offset = if (append) loaded else 0
        _state.update { it.copy(loading = !append, loadingMore = append, error = null) }
        try {
            when (tab) {
                1 -> {
                    val reply = api.artistsPage(q, sort, seed, offset, pageSize)
                    if (gen != generation) return
                    val items = if (append) _state.value.artists + reply.artists else reply.artists
                    loaded = items.size
                    _state.update { it.copy(artists = items, total = reply.total, loading = false, loadingMore = false) }
                }
                2 -> {
                    val reply = api.albumsPage(q = q, sort = sort, seed = seed, offset = offset, limit = pageSize)
                    if (gen != generation) return
                    val items = if (append) _state.value.albums + reply.albums else reply.albums
                    loaded = items.size
                    _state.update { it.copy(albums = items, total = reply.total, loading = false, loadingMore = false) }
                }
                else -> {
                    val page: LibraryPage = api.libraryPage(q, sort, seed, offset, pageSize)
                    if (gen != generation) return
                    val items = if (append) _state.value.tracks + page.tracks else page.tracks
                    loaded = items.size
                    _state.update { it.copy(tracks = items, total = page.total, loading = false, loadingMore = false) }
                }
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            if (gen == generation) _state.update { it.copy(loading = false, loadingMore = false, error = e.message) }
        }
    }

    /** Следующая страница последних запроса; ничего, если страница не нужна или уже грузится. */
    suspend fun loadMore() {
        if (!canLoadMore()) return
        load(lastTab, lastQuery, lastSort, lastSeed, append = true)
    }

    /** Перезагрузка текущей страницы с начала (pull-to-refresh). */
    suspend fun reload() = load(lastTab, lastQuery, lastSort, lastSeed, append = false)
}
