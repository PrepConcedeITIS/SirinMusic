package ru.rainedev.sirinmusic

import ru.rainedev.sirinmusic.R
import ru.rainedev.sirinmusic.strings
import android.content.Intent
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.viewModels
import androidx.compose.foundation.layout.*
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Info
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.automirrored.rounded.QueueMusic
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.lifecycle.repeatOnLifecycle
import kotlinx.coroutines.delay
import androidx.navigation.NavGraph.Companion.findStartDestination
import androidx.navigation.NavType
import androidx.navigation.navArgument
import androidx.navigation.compose.*
import ru.rainedev.sirinmusic.playback.PlayerUi
import ru.rainedev.sirinmusic.data.ConnectLink
import ru.rainedev.sirinmusic.data.Track
import ru.rainedev.sirinmusic.downloads.FAVORITES_BATCH_ID
import ru.rainedev.sirinmusic.downloads.albumBatchId
import ru.rainedev.sirinmusic.downloads.playlistBatchId
import ru.rainedev.sirinmusic.ui.*
import ru.rainedev.sirinmusic.ui.theme.SirinMusicTheme

/** Сегмент маршрута: пробелы, «/», «%» и «+» в именах артистов и альбомов кодируются. */
private fun encodeRouteSegment(value: String): String =
    java.net.URLEncoder.encode(value, "UTF-8").replace("+", "%20")

/**
 * Navigation может отдать аргумент уже декодированным; декодируем ещё раз только
 * если в значении остался «%» (то есть оно всё ещё кодируется), иначе — как есть.
 */
private fun decodeRouteSegment(value: String?): String? = value?.let { raw ->
    if (!raw.contains('%')) raw
    else runCatching { java.net.URLDecoder.decode(raw, "UTF-8") }.getOrDefault(raw)
}

class MainActivity : ru.rainedev.sirinmusic.SirinActivity() {
    // Same instance as viewModel() in SirinContent (same owner and default key).
    private val vm: AppViewModel by viewModels { AppViewModel.Factory(application as SirinApp) }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val app = application as SirinApp
        app.updates.checkOnLaunch()
        // musik://connect?url=…&token=… from the system camera. After recreation the Intent
        // is the same one: an unused link is still in the ViewModel (or, after process
        // death, restored from the Intent by its saved marker); a used one must not come back.
        if (savedInstanceState == null) linkFrom(intent)?.let(vm.pendingLink::offer)
        else vm.pendingLink.restore(linkFrom(intent), savedInstanceState.getString(KEY_PENDING_LINK))
        vm.pendingPlayerNavigation.restore(
            intent?.action == PendingPlayerNavigation.ACTION_OPEN_PLAYER,
            savedInstanceState?.getBoolean(KEY_PENDING_PLAYER),
        )
        setContent {
            val appearance by app.settings.appearance.collectAsStateWithLifecycle()
            SirinMusicTheme(appearance) { Surface(Modifier.fillMaxSize()) {
                SirinContent(app, onPlayerNavigationConsumed = {
                    if (intent?.action == PendingPlayerNavigation.ACTION_OPEN_PLAYER) {
                        setIntent(Intent(intent).setAction(null))
                    }
                })
            } }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        // The accepted link becomes the Activity's Intent, so a recreated Activity
        // reads this link (and matches its saved marker), not the launch one.
        setIntent(intent)
        linkFrom(intent)?.let(vm.pendingLink::offer)
        if (intent.action == PendingPlayerNavigation.ACTION_OPEN_PLAYER) vm.pendingPlayerNavigation.offer()
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        vm.pendingLink.marker()?.let { outState.putString(KEY_PENDING_LINK, it) }
        outState.putBoolean(KEY_PENDING_PLAYER, vm.pendingPlayerNavigation.requested.value)
    }

    private fun linkFrom(intent: Intent?): ConnectLink? =
        intent?.takeIf { it.action == Intent.ACTION_VIEW }?.dataString?.let(ConnectLink::parse)

    private companion object {
        const val KEY_PENDING_LINK = "pending_link_marker"
        const val KEY_PENDING_PLAYER = "pending_player_navigation"
    }
}

private data class Destination(val route: String, val label: String, val icon: ImageVector)

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun SirinContent(app: SirinApp, onPlayerNavigationConsumed: () -> Unit) {
    val vm: AppViewModel = viewModel(factory = AppViewModel.Factory(app))
    val state by vm.state.collectAsStateWithLifecycle()
    val pendingLink by vm.pendingLink.value.collectAsStateWithLifecycle()
    val openPlayer by vm.pendingPlayerNavigation.requested.collectAsStateWithLifecycle()
    val player by vm.playback.ui.collectAsStateWithLifecycle()
    FeedbackToast(state.message, player.error, vm::dismissMessage, vm.playback::dismissError)
    val owner = LocalLifecycleOwner.current
    LaunchedEffect(owner, vm) {
        owner.lifecycle.repeatOnLifecycle(Lifecycle.State.RESUMED) {
            vm.onForeground()
            while (true) {
                delay(30_000)
                vm.checkLibraryChanges()
            }
        }
    }
    if (!state.loggedIn) {
        LoginScreen(vm.savedUrl, vm.savedToken, state.checking, state.loginError, vm::login,
            pendingLink, vm.pendingLink::consume,
            onPasswordSubmit = vm::loginPassword, profiles = state.loginProfiles,
            onChooseProfile = vm::chooseLoginProfile, onCancelProfiles = vm::cancelAccountLogin,
            onAnonymousSubmit = vm::loginWithoutToken)
        return
    }
    LaunchedEffect(pendingLink) {
        if (pendingLink != null && vm.pendingLink.consume() != null) {
            vm.showMessage(strings(R.string.main_activity_1))
        }
    }
    key(vm.savedUrl, vm.savedToken) {
        ConnectedContent(app, vm, state, player, openPlayer, onPlayerNavigationConsumed)
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun ConnectedContent(app: SirinApp, vm: AppViewModel, state: AppState, player: PlayerUi,
    openPlayer: Boolean, onPlayerNavigationConsumed: () -> Unit) {
    val context = androidx.compose.ui.platform.LocalContext.current
    // Прогресс — отдельный поток: тикер 500 мс не пересобирает списки экранов.
    val progress by vm.playback.progress.collectAsStateWithLifecycle()
    // Ручные загрузки видны только при включённом кешировании музыки.
    val cacheSettings by app.settings.cache.collectAsStateWithLifecycle()
    val downloadsEnabled = cacheSettings.cacheMusic
    val dl = app.downloads
    val onDownloadTrack: ((Track) -> Unit)? = if (downloadsEnabled) dl::enqueue else null
    val onCancelDownloadTrack: ((Long) -> Unit)? = if (downloadsEnabled) dl::cancel else null
    fun downloadFavorites() { dl.enqueueAll(state.favorites, FAVORITES_BATCH_ID) }
    fun cancelFavoritesDownload() { dl.cancelBatch(FAVORITES_BATCH_ID) }
    val nav = rememberNavController()
    // Постраничная библиотека живёт на уровне контента: переживает переключение вкладок.
    val pager = remember { LibraryPager(app.api) }
    val entry by nav.currentBackStackEntryAsState()
    val route = entry?.destination?.route ?: "home"
    var showPassport by remember(route, player.current?.key, vm.savedUrl, vm.savedToken) { mutableStateOf(false) }
    if (route == "now" && showPassport) player.current?.let { track ->
        TrackPassportPopup(track, app.api, vm.savedUrl + "|" + vm.savedToken) { showPassport = false }
    }
    LaunchedEffect(route) {
        if (route == "home" || route == "library" || route.startsWith("pick/")) vm.refreshContent(force = false)
    }
    val destinations = listOf(Destination("home", strings(R.string.main_activity_2), Icons.Rounded.Home),
        Destination("library", strings(R.string.main_activity_3), Icons.Rounded.LibraryMusic),
        Destination("playlists", strings(R.string.main_activity_4), Icons.AutoMirrored.Rounded.QueueMusic),
        Destination("history", strings(R.string.history_title), Icons.Rounded.History),
        Destination("profile", strings(R.string.main_activity_5), Icons.Rounded.Person))
    // Всё, что не пять основных экранов, — detail: свой топбар с «назад», но нижняя
    // навигация и мини-плеер остаются — у detail-экранов нет особого интерфейса.
    val isDetail = route !in setOf("home", "library", "playlists", "history", "profile")
    // Нижняя навигация и мини-плеер видны везде, кроме полного плеера ("now" сам является плеером).
    val showBottomChrome = route != "now"
    // На detail-экранах подсветка остаётся у главного экрана, с которого пришли.
    var lastMainRoute by rememberSaveable { mutableStateOf("home") }
    LaunchedEffect(route) { if (!isDetail) lastMainRoute = route }
    val isMainSelected: (String) -> Boolean = { r -> route == r || (isDetail && lastMainRoute == r) }
    var addTrackId by rememberSaveable { mutableStateOf<Long?>(null) }
    // Массовое «в плейлист» со страницы артиста/альбома: id через запятую.
    var addBatch by rememberSaveable { mutableStateOf<String?>(null) }
    fun openArtist(name: String) {
        if (name.isBlank()) return
        nav.navigate("artist/${encodeRouteSegment(name)}")
    }
    fun openAlbum(artist: String, album: String) {
        if (album.isBlank()) return
        nav.navigate("album/${encodeRouteSegment(artist)}/${encodeRouteSegment(album)}")
    }
    /** Трек в очередь текущей сессии: «Следующим»/«В конец» (POST /api/session/queue). */
    fun enqueueTracks(tracks: List<Track>, position: String) =
        vm.playback.enqueueTracks(tracks, position) { error ->
            vm.showMessage(error ?: strings(if (position == "next") R.string.queue_toast_next else R.string.queue_toast_end))
        }
    fun mainRoute(target: String) {
        nav.navigate(target) {
            popUpTo(nav.graph.findStartDestination().id) { saveState = true }
            launchSingleTop = true; restoreState = true
        }
    }
    fun openNow() { nav.navigate("now") { launchSingleTop = true } }
    LaunchedEffect(openPlayer, entry) {
        if (openPlayer && entry != null) {
            openNow()
            vm.pendingPlayerNavigation.consume()
            onPlayerNavigationConsumed()
        }
    }
    val title = when {
        route == "now" -> strings(R.string.main_activity_6)
        route == "lyrics" -> strings(R.string.main_activity_7)
        route == "favorites" -> strings(R.string.main_activity_8)
        route.startsWith("artist/") -> decodeRouteSegment(entry?.arguments?.getString("name")).orEmpty()
        route.startsWith("album/") -> decodeRouteSegment(entry?.arguments?.getString("album")).orEmpty()
        route.startsWith("pick/") -> strings(R.string.main_activity_9)
        route.startsWith("playlist/") -> strings(R.string.main_activity_10)
        route.startsWith("mix/") -> strings(R.string.home_screen_8)
        else -> destinations.firstOrNull { it.route == route }?.label ?: "Sirin Music"
    }
    BoxWithConstraints(Modifier.fillMaxSize()) {
        val wide = maxWidth >= 600.dp
        Row(Modifier.fillMaxSize()) {
            if (wide && showBottomChrome) NavigationRail(
                // rainedev: рейл сливается с фоном, активный пункт — accent на accent-15% контейнере.
                containerColor = MaterialTheme.colorScheme.background,
            ) {
                destinations.forEach { destination ->
                    NavigationRailItem(selected = isMainSelected(destination.route), onClick = { mainRoute(destination.route) },
                        colors = NavigationRailItemDefaults.colors(
                            indicatorColor = MaterialTheme.colorScheme.primaryContainer,
                            selectedIconColor = MaterialTheme.colorScheme.primary,
                            selectedTextColor = MaterialTheme.colorScheme.primary,
                            unselectedIconColor = MaterialTheme.colorScheme.onSurfaceVariant,
                            unselectedTextColor = MaterialTheme.colorScheme.onSurfaceVariant,
                        ),
                        icon = { Icon(destination.icon, null) }, label = { Text(destination.label) })
                }
            }
            Scaffold(modifier = Modifier.weight(1f),
                topBar = { Box {
                    // rainedev: топбар — тот же фон, что и страница, без возвышения и рамки.
                    TopAppBar(colors = TopAppBarDefaults.topAppBarColors(
                        containerColor = MaterialTheme.colorScheme.background,
                        scrolledContainerColor = MaterialTheme.colorScheme.background,
                    ),
                    title = { Text(title) }, navigationIcon = {
                    if (isDetail) IconButton(onClick = { nav.popBackStack() }) { Icon(Icons.AutoMirrored.Rounded.ArrowBack, strings(R.string.about_activity_2)) }
                }, actions = {
                    if (route == "now") {
                        TrackShareButton(player.current, vm::artworkUrl)
                        IconButton(onClick = { showPassport = true }, enabled = player.current != null) {
                            Icon(Icons.Outlined.Info, strings(R.string.track_passport_title))
                        }
                    }
                    if (!isDetail) IconButton(onClick = { context.startActivity(Intent(context, SettingsActivity::class.java)) }) {
                        Icon(Icons.Rounded.Settings, strings(R.string.main_activity_11))
                    }
                    })
                    if (route in setOf("home", "library", "playlists", "history", "profile")) {
                        SnowfallBackground(Modifier.matchParentSize(), flakeCount = 18)
                    }
                } },
                bottomBar = {
                    if (showBottomChrome) Column {
                        MiniPlayer(player, progress, vm::artworkUrl, ::openNow, vm.playback::togglePlay, { vm.playback.skip() })
                        if (!wide) NavigationBar(containerColor = MaterialTheme.colorScheme.background) {
                            destinations.forEach { destination ->
                                NavigationBarItem(selected = isMainSelected(destination.route), onClick = { mainRoute(destination.route) },
                                    colors = NavigationBarItemDefaults.colors(
                                        indicatorColor = MaterialTheme.colorScheme.primaryContainer,
                                        selectedIconColor = MaterialTheme.colorScheme.primary,
                                        selectedTextColor = MaterialTheme.colorScheme.primary,
                                        unselectedIconColor = MaterialTheme.colorScheme.onSurfaceVariant,
                                        unselectedTextColor = MaterialTheme.colorScheme.onSurfaceVariant,
                                    ),
                                    icon = { Icon(destination.icon, null) }, label = { Text(destination.label) })
                            }
                        }
                    }
                }) { padding ->
                Box(Modifier.fillMaxSize(), contentAlignment = androidx.compose.ui.Alignment.TopCenter) {
                NavHost(modifier = Modifier.widthIn(max = if (route == "profile" || route == "lyrics" || route == "history") 760.dp else 1200.dp).fillMaxSize(), navController = nav, startDestination = "home") {
                    composable("home") {
                        HomeScreen(state.mixes, state.favorites, player.maturity, vm::artworkUrl,
                            { vm.playback.startRadio() }, { nav.navigate("mix/${encodeRouteSegment(it)}") }, { vm.playback.playFavorite(it, state.favorites) }, padding,
                            onFavorites = { nav.navigate("favorites") }, onShare = vm::shareRadio,
                            onRefreshMixes = vm::refreshServerMixes, refreshingMixes = "mix-refresh" in state.busy, sharing = "shares" in state.busy,
                            recommendations = state.favoriteRecommendations, recommendationsLoading = state.favoriteRecommendationsLoading,
                            recommendationsError = state.favoriteRecommendationsError, onRefreshRecommendations = vm::loadFavoriteRecommendations,
                            // Как на вебе: карточки артиста/альбома открывают страницы, а не запускают воспроизведение.
                            onRecommendationTrack = { vm.playback.playTrack(it) }, onRecommendationArtist = ::openArtist,
                            onRecommendationAlbum = { artist, album -> openAlbum(artist, album) },
                            refreshing = state.libraryLoading, onRefresh = { vm.refreshContent() },
                            onEnqueue = { track, position -> enqueueTracks(listOf(track), position) })
                    }
                    composable("library") {
                        LibraryScreen(state, pager, player.ratings, player.ratingPending, player.sessionId != null, vm::artworkUrl, { vm.playback.playTrack(it) },
                            ::openArtist, ::openAlbum, vm::toggleFavorite,
                            vm::toggleArtistFavorite, vm::toggleAlbumFavorite, vm.playback::rate, { addTrackId = it }, padding,
                            onFavoriteTrack = { track -> vm.playback.playFavorite(track, state.favorites) }, onRefresh = { vm.refreshContent() },
                            showDownloaded = true,
                            onPlayShuffled = { tracks -> vm.playback.playList(tracks, 0, strings(R.string.library_downloaded)) },
                            onEnqueue = { track, position -> enqueueTracks(listOf(track), position) },
                            downloads = state.downloads.takeIf { downloadsEnabled },
                            onDownload = onDownloadTrack, onCancelDownload = onCancelDownloadTrack,
                            onDownloadFavorites = if (downloadsEnabled) ::downloadFavorites else null,
                            onCancelFavoritesDownload = if (downloadsEnabled) ::cancelFavoritesDownload else null)
                    }
                    composable("favorites") {
                        LibraryScreen(state, pager, player.ratings, player.ratingPending, player.sessionId != null, vm::artworkUrl, { vm.playback.playFavorite(it, state.favorites) },
                            ::openArtist, ::openAlbum, vm::toggleFavorite,
                            vm::toggleArtistFavorite, vm::toggleAlbumFavorite, vm.playback::rate, { addTrackId = it }, padding, favoritesOnly = true,
                            onRefresh = { vm.refreshContent() },
                            onEnqueue = { track, position -> enqueueTracks(listOf(track), position) },
                            downloads = state.downloads.takeIf { downloadsEnabled },
                            onDownload = onDownloadTrack, onCancelDownload = onCancelDownloadTrack,
                            onDownloadFavorites = if (downloadsEnabled) ::downloadFavorites else null,
                            onCancelFavoritesDownload = if (downloadsEnabled) ::cancelFavoritesDownload else null)
                    }
                    // Страницы артиста/альбома: ничего не играет, пока не нажата явная кнопка
                    // или трек (тогда очередь строится из показанного списка).
                    composable("artist/{name}", arguments = listOf(navArgument("name") { type = NavType.StringType })) { stack ->
                        val name = decodeRouteSegment(stack.arguments?.getString("name"))
                        LaunchedEffect(name) { if (name == null) nav.popBackStack() }
                        if (name != null) {
                            ArtistScreen(name, state, app.api, player.ratings, player.ratingPending, player.sessionId != null, vm::artworkUrl,
                                { list -> vm.playback.playArtist(name, list) }, { vm.playback.startRadio(artist = name) },
                                { ids -> addBatch = ids.joinToString(",") },
                                { vm.toggleArtistFavorite(name) }, ::openAlbum,
                                { list, index -> vm.playback.playList(list, index, name) },
                                vm::toggleFavorite, vm.playback::rate, { addTrackId = it }, padding,
                                onEnqueue = { track, position -> enqueueTracks(listOf(track), position) },
                                downloads = state.downloads.takeIf { downloadsEnabled },
                                onDownload = onDownloadTrack, onCancelDownload = onCancelDownloadTrack)
                        }
                    }
                    composable("album/{artist}/{album}", arguments = listOf(
                        navArgument("artist") { type = NavType.StringType },
                        navArgument("album") { type = NavType.StringType })) { stack ->
                        val artist = decodeRouteSegment(stack.arguments?.getString("artist")).orEmpty()
                        val album = decodeRouteSegment(stack.arguments?.getString("album"))
                        LaunchedEffect(album) { if (album == null) nav.popBackStack() }
                        if (album != null) {
                            AlbumScreen(artist, album, state, app.api, player.ratings, player.ratingPending, player.sessionId != null, vm::artworkUrl,
                                { list -> vm.playback.playAlbum(artist, album, list) }, { vm.playback.startRadio(artist = artist, album = album) },
                                { ids -> addBatch = ids.joinToString(",") },
                                { position -> vm.playback.enqueueAlbum(artist, album, position) { error ->
                                    vm.showMessage(error ?: strings(if (position == "next") R.string.queue_toast_next else R.string.queue_toast_end))
                                } },
                                { vm.toggleAlbumFavorite(artist, album) }, ::openArtist,
                                { list, index -> vm.playback.playList(list, index, "$artist — $album") },
                                vm::toggleFavorite, vm.playback::rate, { addTrackId = it }, padding,
                                onEnqueue = { track, position -> enqueueTracks(listOf(track), position) },
                                downloads = state.downloads.takeIf { downloadsEnabled },
                                onDownload = onDownloadTrack, onCancelDownload = onCancelDownloadTrack,
                                onDownloadAlbum = if (downloadsEnabled) ({ tracks -> dl.enqueueAll(tracks, albumBatchId(artist, album)) }) else null,
                                onCancelAlbumDownload = if (downloadsEnabled) ({ dl.cancelBatch(albumBatchId(artist, album)) }) else null)
                        }
                    }
                    // Подборка открывается как страница (как альбом), а не запускается сразу.
                    composable("mix/{kind}", arguments = listOf(navArgument("kind") { type = NavType.StringType })) { stack ->
                        val kind = decodeRouteSegment(stack.arguments?.getString("kind")).orEmpty()
                        if (kind.isNotEmpty()) {
                            MixScreen(kind, state, app.api, player.ratings, player.ratingPending,
                                player.sessionId != null, vm::artworkUrl,
                                { list, index -> vm.playback.playMix(kind, list.getOrNull(index)) },
                                vm::toggleFavorite, vm.playback::rate, { addTrackId = it },
                                onEnqueue = { track, position -> enqueueTracks(listOf(track), position) }, padding,
                                downloads = state.downloads.takeIf { downloadsEnabled },
                                onDownload = onDownloadTrack, onCancelDownload = onCancelDownloadTrack)
                        }
                    }
                    composable("playlists") {
                        PlaylistsScreen(state, vm::artworkUrl, { nav.navigate("playlist/$it") }, { vm.openPlaylistEditor() }, vm::loadPlaylists, padding)
                    }
                    composable("history") {
                        HistoryScreen(app.api, padding, onPlayTrack = { vm.playback.playTrack(it) })
                    }
                    composable("playlist/{id}", arguments = listOf(navArgument("id") { type = NavType.LongType })) { backStack ->
                        val id = backStack.arguments!!.getLong("id")
                        LaunchedEffect(id) { vm.openPlaylist(id) }
                        DisposableEffect(id) { onDispose { vm.closePlaylist() } }
                        PlaylistDetailScreen(state, vm::artworkUrl, vm.playback::playPlaylist, vm::openPlaylistEditor, vm::deletePlaylist,
                            vm::removeFromPlaylist, vm::movePlaylistItem, { nav.navigate("pick/$id") }, { vm.openPlaylist(id) }, padding,
                            onEnqueue = { track, position -> enqueueTracks(listOf(track), position) },
                            downloads = state.downloads.takeIf { downloadsEnabled },
                            onDownload = onDownloadTrack, onCancelDownload = onCancelDownloadTrack,
                            onDownloadPlaylist = if (downloadsEnabled) ({ tracks -> dl.enqueueAll(tracks, playlistBatchId(id)) }) else null,
                            onCancelPlaylistDownload = if (downloadsEnabled) ({ dl.cancelBatch(playlistBatchId(id)) }) else null)
                        LaunchedEffect(state.playlistState.deletedId) {
                            if (state.playlistState.deletedId == id) {
                                vm.consumePlaylistDeletion(id)
                                nav.popBackStack()
                            }
                        }
                    }
                    composable("pick/{id}", arguments = listOf(navArgument("id") { type = NavType.LongType })) { stack ->
                        val id = stack.arguments!!.getLong("id")
                        LibraryScreen(state, pager, player.ratings, player.ratingPending, player.sessionId != null, vm::artworkUrl, { vm.addToPlaylist(id, it.key) },
                            { }, { _, _ -> }, vm::toggleFavorite, vm::toggleArtistFavorite, vm::toggleAlbumFavorite,
                            vm.playback::rate, { vm.addToPlaylist(id, it) }, padding, selectionMode = true,
                            onRefresh = { vm.refreshContent() })
                    }
                    composable("now") {
                        NowPlayingScreen(player, progress, vm::artworkUrl, vm.playback::togglePlay, { vm.playback.skip() },
                            vm.playback::dislike, { player.current?.let { vm.toggleFavorite(it.key) } }, vm.playback::seekTo,
                            { id, index -> if (player.fixed) vm.playback.jumpToIndex(index) else vm.playback.jumpTo(id) }, padding, onLike = vm.playback::like,
                            onLyrics = { nav.navigate("lyrics") }, onAddToPlaylist = { addTrackId = player.current?.key },
                            onRadioFromTrack = { player.current?.let { vm.playback.startRadio(it.key) } },
                            onToggleRepeat = vm.playback::toggleRepeat,
                            favoriteBusy = player.current?.let { "favorite:${it.key}" in state.busy } == true,
                            onPrevious = { vm.playback.previous() },
                            onTuneRadio = vm.playback::tuneRadio,
                            onOpenArtist = ::openArtist,
                            onOpenAlbum = { t -> openAlbum(albumOwnerOf(t), t.album?.trim().orEmpty()) },
                            onRemoveQueue = { index -> vm.playback.removeFromQueue(index) { error -> error?.let { vm.showMessage(it) } } })
                    }
                    composable("lyrics") { LyricsScreen(app.api, player, progress, vm.playback::seekTo, padding,
                        connectionKey = vm.savedUrl + "|" + vm.savedToken) }
                    composable("profile") {
                        LaunchedEffect(Unit) { vm.loadProfile() }
                        ProfileScreen(vm.savedUrl, state.serverTracks, state.serverVersion, player.maturity, state.profile,
                            state.favorites.size, vm::loadProfile, { vm.logout() }, padding,
                            onFavorites = { nav.navigate("favorites") }, state = state,
                            contextIds = player.contextIds, hasSession = player.sessionId != null && !player.fixed,
                            onExplore = vm::saveExplore, onCreateContext = vm::createContext,
                            onToggleContext = vm::toggleContext, onDeleteContext = vm::deleteContext,
                            onRestoreRule = vm::restoreRule, onCreateShare = { vm.createShare() },
                            onShare = { share ->
                                try { shareRadioLink(context, share.url) }
                                catch (e: Exception) { vm.showMessage(strings(R.string.main_activity_12)) }
                            }, onRevokeShare = vm::revokeShare)
                    }
                }
                }
            }
        }
    }
    LaunchedEffect(state.shareToSend) {
        state.shareToSend?.let { share ->
            try { shareRadioLink(context, share.url) }
            catch (e: Exception) { vm.showMessage(strings(R.string.main_activity_12)) }
            finally { vm.consumeShare() }
        }
    }
    state.playlistState.editor?.let { draft ->
        PlaylistEditor(draft, state.playlistState.busy, app.api, vm::changePlaylistName,
            vm::changePlaylistDescription, vm::changePlaylistSmart, vm::changePlaylistRuleJson,
            vm::dismissPlaylistEditor, vm::savePlaylistEditor)
    }
    if (addTrackId != null) AddToPlaylistSheet(state.playlists, "playlist-mutation" in state.busy,
        onSelect = { id -> addTrackId?.let { vm.addToPlaylist(id, it) }; addTrackId = null },
        onCreate = { addTrackId = null; mainRoute("playlists") }, onDismiss = { addTrackId = null })
    addBatch?.let { batch ->
        AddToPlaylistSheet(state.playlists, "playlist-mutation" in state.busy,
            onSelect = { id ->
                vm.addTracksToPlaylist(id, batch.split(",").mapNotNull { it.toLongOrNull()?.takeIf { v -> v > 0 } })
                addBatch = null
            },
            onCreate = { addBatch = null; mainRoute("playlists") }, onDismiss = { addBatch = null })
    }
}
