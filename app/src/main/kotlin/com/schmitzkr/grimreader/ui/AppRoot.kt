package com.schmitzkr.grimreader.ui

import androidx.compose.animation.AnimatedContentTransitionScope
import androidx.compose.animation.AnimatedContentTransitionScope.SlideDirection
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.EnterTransition
import androidx.compose.animation.ExitTransition
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import com.schmitzkr.grimreader.ui.adaptive.WindowHeight
import com.schmitzkr.grimreader.ui.adaptive.rememberWindowHeight
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Home
import androidx.compose.material.icons.outlined.LibraryBooks
import androidx.compose.material.icons.outlined.Settings
import androidx.compose.material.icons.rounded.Home
import androidx.compose.material.icons.rounded.LibraryBooks
import androidx.compose.material.icons.rounded.Settings
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.SwipeToDismissBox
import androidx.compose.material3.SwipeToDismissBoxValue
import androidx.compose.material3.rememberSwipeToDismissBoxState
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.navigation.NavBackStackEntry
import androidx.navigation.NavDestination.Companion.hierarchy
import androidx.navigation.NavGraph.Companion.findStartDestination
import androidx.navigation.NavHostController
import androidx.navigation.NavType
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.currentBackStackEntryAsState
import androidx.navigation.compose.rememberNavController
import androidx.navigation.navArgument
import com.schmitzkr.grimreader.data.AppState
import com.schmitzkr.grimreader.ui.auth.LoginScreen
import com.schmitzkr.grimreader.ui.book.BookDetailScreen
import com.schmitzkr.grimreader.ui.components.FloatingNavBar
import com.schmitzkr.grimreader.ui.components.NavItem
import com.schmitzkr.grimreader.ui.home.HomeScreen
import com.schmitzkr.grimreader.ui.library.LibrariesScreen
import com.schmitzkr.grimreader.ui.library.LibraryScreen
import com.schmitzkr.grimreader.ui.onboarding.ServerUrlScreen
import com.schmitzkr.grimreader.ui.player.MiniPlayer
import com.schmitzkr.grimreader.ui.player.PlayerScreen
import com.schmitzkr.grimreader.ui.settings.SettingsScreen
import com.schmitzkr.grimreader.ui.stats.StatsScreen
import com.schmitzkr.grimreader.ui.downloads.DownloadsScreen
import com.schmitzkr.grimreader.ui.browse.AuthorTitledList
import com.schmitzkr.grimreader.ui.browse.BookListViewModel
import com.schmitzkr.grimreader.ui.browse.BrowseScreen
import com.schmitzkr.grimreader.ui.browse.TitledBookList
import com.schmitzkr.grimreader.ui.search.SearchScreen
import com.schmitzkr.grimreader.ui.reader.EpubReaderScreen
import com.schmitzkr.grimreader.ui.reader.PageReaderScreen
import com.schmitzkr.grimreader.core.model.PageFormat
import com.schmitzkr.grimreader.core.model.ReadingTarget
import android.net.Uri
import androidx.compose.material.icons.outlined.CloudDownload
import androidx.compose.material.icons.outlined.Explore
import androidx.compose.material.icons.rounded.CloudDownload
import androidx.compose.material.icons.rounded.Explore
import androidx.hilt.navigation.compose.hiltViewModel

object Routes {
    const val HOME = "home"
    const val LIBRARIES = "libraries"
    const val BROWSE = "browse"
    const val SETTINGS = "settings"
    const val LIBRARY = "library/{id}"
    const val BOOK = "book/{id}"
    const val PLAYER = "player"
    const val SEARCH = "search"
    const val SERIES = "series/{name}"
    const val AUTHOR = "author/{id}"
    const val SHELF = "shelf/{id}"
    const val MAGIC_SHELF = "magic/{id}"

    fun library(id: Long) = "library/$id"
    fun book(id: Long) = "book/$id"
    fun series(name: String) = "series/${Uri.encode(name)}"
    fun author(id: Long) = "author/$id"
    fun shelf(id: Long) = "shelf/$id"
    fun magicShelf(id: Long) = "magic/$id"

    const val STATS = "stats"
    const val DOWNLOADS = "downloads"
    const val EPUB = "epub/{id}?file={file}"
    fun epub(id: Long, fileId: Long? = null) = "epub/$id" + (fileId?.let { "?file=$it" } ?: "")
    const val READER = "reader/{format}/{id}?start={start}"
    /** [fromStart] opens at the first page whatever the saved place. */
    fun reader(format: PageFormat, id: Long, fromStart: Boolean = false) =
        "reader/${format.name.lowercase()}/$id" + if (fromStart) "?start=true" else ""

    fun reading(id: Long, target: ReadingTarget) = when (target) {
        is ReadingTarget.Ebook -> epub(id, target.fileId)
        is ReadingTarget.Pages -> reader(target.format, id)
    }
}

/** Picks the screen from the auth state; everything signed-in lives in [MainShell]. */
@Composable
fun AppRoot(vm: RootViewModel) {
    val state by vm.appState.collectAsStateWithLifecycle()
    Surface(modifier = Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.surface) {
        when (val s = state) {
            AppState.Loading -> Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                CircularProgressIndicator()
            }
            AppState.NeedsServer -> ServerUrlScreen()
            is AppState.SignedOut -> LoginScreen(sessionExpired = s.sessionExpired)
            AppState.SignedIn -> MainShell(vm)
        }
    }
}

private val baseTabs = listOf(
    NavItem(Routes.HOME, "Home", Icons.Outlined.Home, Icons.Rounded.Home),
    NavItem(Routes.LIBRARIES, "Libraries", Icons.Outlined.LibraryBooks, Icons.Rounded.LibraryBooks),
    NavItem(Routes.BROWSE, "Browse", Icons.Outlined.Explore, Icons.Rounded.Explore),
    NavItem(Routes.SETTINGS, "Settings", Icons.Outlined.Settings, Icons.Rounded.Settings),
)

private val downloadsTab = NavItem(Routes.DOWNLOADS, "Downloads", Icons.Outlined.CloudDownload, Icons.Rounded.CloudDownload)

@Composable
private fun MainShell(vm: RootViewModel) {
    val nav = rememberNavController()
    val backStack by nav.currentBackStackEntryAsState()
    val destination = backStack?.destination
    val showDownloadsTab by vm.showDownloadsTab.collectAsStateWithLifecycle()
    val tabs = remember(showDownloadsTab) {
        if (showDownloadsTab) {
            listOf(baseTabs[0], baseTabs[1], baseTabs[2], downloadsTab, baseTabs[3])
        } else {
            baseTabs
        }
    }
    val onTab = tabs.any { tab -> destination?.hierarchy?.any { it.route == tab.route } == true }
    val playback by vm.player.state.collectAsStateWithLifecycle()
    val updateAvailable by vm.updateAvailable.collectAsStateWithLifecycle()
    LifecycleEventEffect(Lifecycle.Event.ON_START) { vm.checkForUpdates() }
    // Every full-screen reading surface has its own floating bottom controls
    // (the player screen, and each book reader's own page slider/chevrons)
    // that the floating mini player would otherwise sit on top of.
    val onReadingSurface = destination?.route in setOf(Routes.PLAYER, Routes.EPUB, Routes.READER)

    Box(Modifier.fillMaxSize()) {
        NavHost(
            navController = nav,
            startDestination = Routes.HOME,
            modifier = Modifier.fillMaxSize(),
            enterTransition = { enterPage(tabs, SlideDirection.Start) },
            exitTransition = { exitPage(tabs, SlideDirection.Start) },
            popEnterTransition = { enterPage(tabs, SlideDirection.End) },
            popExitTransition = { exitPage(tabs, SlideDirection.End) },
            predictivePopEnterTransition = { _ -> enterPage(tabs, SlideDirection.End) },
            predictivePopExitTransition = { _ -> exitPage(tabs, SlideDirection.End) },
        ) {
            composable(Routes.HOME) {
                HomeScreen(
                    onOpenBook = { nav.navigate(Routes.book(it)) },
                    onOpenSearch = { nav.navigate(Routes.SEARCH) },
                    onOpenMagicShelf = { nav.navigate(Routes.magicShelf(it)) },
                    // singleTop: a double tap must not stack two players or readers.
                    onOpenPlayer = { nav.navigate(Routes.PLAYER) { launchSingleTop = true } },
                    onRead = { id, target -> nav.navigate(Routes.reading(id, target)) { launchSingleTop = true } },
                )
            }
            composable(Routes.BROWSE) {
                BrowseScreen(
                    onOpenSeries = { nav.navigate(Routes.series(it)) },
                    onOpenAuthor = { nav.navigate(Routes.author(it)) },
                    onOpenShelf = { nav.navigate(Routes.shelf(it)) },
                    onOpenMagicShelf = { nav.navigate(Routes.magicShelf(it)) },
                    onOpenDownloads = { if (showDownloadsTab) nav.navigateToTab(Routes.DOWNLOADS) else nav.navigate(Routes.DOWNLOADS) },
                )
            }
            composable(Routes.SEARCH) {
                SearchScreen(onBack = { nav.popBackStack() }, onOpenBook = { nav.navigate(Routes.book(it)) })
            }
            composable(Routes.SERIES, arguments = listOf(navArgument("name") { type = NavType.StringType })) { entry ->
                // Navigation has already decoded the path argument; decoding again corrupts names containing '%'.
                val name = entry.arguments?.getString("name") ?: "null" // StringType parses the literal "null" to null
                TitledBookList(
                    title = name,
                    onBack = { nav.popBackStack() },
                    onOpenBook = { nav.navigate(Routes.book(it)) },
                    vm = hiltViewModel(key = "series-$name"),
                    showSubtitles = true,
                    start = { it.seriesBooks(name) },
                )
            }
            composable(Routes.AUTHOR, arguments = listOf(navArgument("id") { type = NavType.LongType })) { entry ->
                val id = entry.arguments!!.getLong("id")
                val vm: BookListViewModel = hiltViewModel(key = "author-$id")
                AuthorTitledList(id = id, vm = vm, onBack = { nav.popBackStack() }, onOpenBook = { nav.navigate(Routes.book(it)) })
            }
            composable(Routes.SHELF, arguments = listOf(navArgument("id") { type = NavType.LongType })) { entry ->
                val id = entry.arguments!!.getLong("id")
                TitledBookList(
                    title = "Shelf",
                    onBack = { nav.popBackStack() },
                    onOpenBook = { nav.navigate(Routes.book(it)) },
                    vm = hiltViewModel(key = "shelf-$id"),
                    start = { it.shelfBooks(id) },
                )
            }
            composable(Routes.MAGIC_SHELF, arguments = listOf(navArgument("id") { type = NavType.LongType })) { entry ->
                val id = entry.arguments!!.getLong("id")
                TitledBookList(
                    title = "Magic shelf",
                    onBack = { nav.popBackStack() },
                    onOpenBook = { nav.navigate(Routes.book(it)) },
                    vm = hiltViewModel(key = "magic-$id"),
                    start = { it.magicShelfBooks(id) },
                )
            }
            composable(Routes.LIBRARIES) {
                LibrariesScreen(
                    onOpenLibrary = { nav.navigate(Routes.library(it)) },
                    onOpenBook = { nav.navigate(Routes.book(it)) },
                    onOpenSearch = { nav.navigate(Routes.SEARCH) },
                    onOpenDownloads = { if (showDownloadsTab) nav.navigateToTab(Routes.DOWNLOADS) else nav.navigate(Routes.DOWNLOADS) },
                )
            }
            composable(Routes.SETTINGS) {
                SettingsScreen(
                    onOpenStats = { nav.navigate(Routes.STATS) },
                    onOpenDownloads = { if (showDownloadsTab) nav.navigateToTab(Routes.DOWNLOADS) else nav.navigate(Routes.DOWNLOADS) },
                )
            }
            composable(Routes.DOWNLOADS) {
                DownloadsScreen(
                    onBack = if (showDownloadsTab) null else ({ nav.popBackStack() }),
                    onOpenBook = { nav.navigate(Routes.book(it)) },
                )
            }
            composable(Routes.STATS) { StatsScreen(onBack = { nav.popBackStack() }) }
            composable(
                Routes.LIBRARY,
                arguments = listOf(navArgument("id") { type = NavType.LongType }),
            ) { entry ->
                LibraryScreen(
                    libraryId = entry.arguments!!.getLong("id"),
                    onBack = { nav.popBackStack() },
                    onOpenBook = { nav.navigate(Routes.book(it)) },
                    onOpenSearch = { nav.navigate(Routes.SEARCH) },
                )
            }
            composable(
                Routes.BOOK,
                arguments = listOf(navArgument("id") { type = NavType.LongType }),
            ) { entry ->
                BookDetailScreen(
                    bookId = entry.arguments!!.getLong("id"),
                    onBack = { nav.popBackStack() },
                    onOpenBook = { nav.navigate(Routes.book(it)) },
                    onOpenPlayer = { nav.navigate(Routes.PLAYER) },
                    onRead = { target -> nav.navigate(Routes.reading(entry.arguments!!.getLong("id"), target)) },
                    onOpenReader = { format -> nav.navigate(Routes.reader(format, entry.arguments!!.getLong("id"))) },
                    onOpenEpub = { fileId -> nav.navigate(Routes.epub(entry.arguments!!.getLong("id"), fileId)) },
                )
            }
            composable(Routes.PLAYER) { PlayerScreen(onBack = { nav.popBackStack() }) }
            composable(
                Routes.EPUB,
                arguments = listOf(
                    navArgument("id") { type = NavType.LongType },
                    navArgument("file") { type = NavType.LongType; defaultValue = -1L },
                ),
            ) { entry ->
                EpubReaderScreen(
                    bookId = entry.arguments!!.getLong("id"),
                    fileId = entry.arguments!!.getLong("file").takeIf { it >= 0 },
                    onBack = { nav.popBackStack() },
                )
            }
            composable(
                Routes.READER,
                arguments = listOf(
                    navArgument("format") { type = NavType.StringType },
                    navArgument("id") { type = NavType.LongType },
                    navArgument("start") { type = NavType.BoolType; defaultValue = false },
                ),
            ) { entry ->
                val format = PageFormat.valueOf(entry.arguments!!.getString("format")!!.uppercase())
                PageReaderScreen(
                    bookId = entry.arguments!!.getLong("id"),
                    format = format,
                    fromStart = entry.arguments!!.getBoolean("start"),
                    onBack = { nav.popBackStack() },
                    // The next or previous comic in the series takes this reader's place,
                    // so back still leads to wherever the first one was opened from.
                    onOpenComic = { id, fromStart ->
                        nav.navigate(Routes.reader(PageFormat.CBX, id, fromStart)) {
                            popUpTo(Routes.READER) { inclusive = true }
                        }
                    },
                )
            }
        }

        // The floating bottom: mini player above the tab bar, both inset
        // from the edges so nothing touches the screen edge. On a short
        // window (a phone in landscape) they sit side by side instead, so
        // the two do not cover almost half the height.
        val shortWindow = rememberWindowHeight() == WindowHeight.COMPACT
        val showPill = playback.hasBook && !onReadingSurface
        run {
            // Swiping the pill away, either direction, stops playback (the
            // position is saved first) and clears it from the screen. Stopping
            // playback flips `visible` below to false on the same frame the
            // swipe finishes, so the AnimatedVisibility below used to always
            // play its own downward exit on top of -- and fighting -- whichever
            // direction SwipeToDismissBox had just animated the pill off in.
            // Skip that second exit for a swipe dismissal; SwipeToDismissBox's
            // own animation already finished the job. Reset on hasBook going
            // true (a new pill), not on bookId changing, which also happens
            // the moment stop() clears it -- that would race the flag this is
            // meant to preserve through the exit animation.
            var dismissedBySwipe by remember { mutableStateOf(false) }
            LaunchedEffect(playback.hasBook) { if (playback.hasBook) dismissedBySwipe = false }
            val pill: @Composable () -> Unit = {
            AnimatedVisibility(
                visible = showPill,
                enter = slideInVertically { it } + fadeIn(),
                exit = if (dismissedBySwipe) ExitTransition.None else slideOutVertically { it } + fadeOut(),
            ) {
                val dismiss = rememberSwipeToDismissBoxState(
                    confirmValueChange = { value ->
                        if (value != SwipeToDismissBoxValue.Settled) {
                            dismissedBySwipe = true
                            vm.player.stop()
                        }
                        value != SwipeToDismissBoxValue.Settled
                    },
                )
                LaunchedEffect(playback.bookId) { dismiss.snapTo(SwipeToDismissBoxValue.Settled) }
                SwipeToDismissBox(
                    state = dismiss,
                    backgroundContent = {},
                    modifier = Modifier.widthIn(max = 560.dp),
                ) {
                    MiniPlayer(
                        state = playback,
                        onTap = { nav.navigate(Routes.PLAYER) },
                        onTogglePlay = vm.player::togglePlayPause,
                        onForward = vm.player::fastForward,
                        modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp),
                    )
                }
            }
            }
            val bar: @Composable () -> Unit = {
            AnimatedVisibility(visible = onTab, enter = fadeIn(), exit = fadeOut()) {
                FloatingNavBar(
                    items = tabs.map { if (it.route == Routes.SETTINGS) it.copy(badged = updateAvailable) else it },
                    selectedRoute = tabs.firstOrNull { tab ->
                        destination?.hierarchy?.any { it.route == tab.route } == true
                    }?.route,
                    onSelect = { route -> nav.navigateToTab(route) },
                    // The same cap as the mini player above it, so the bar
                    // does not stretch across a tablet.
                    modifier = Modifier.widthIn(max = 560.dp),
                )
            }
            }
            val chrome = Modifier
                .align(Alignment.BottomCenter)
                .navigationBarsPadding()
                .padding(bottom = 8.dp)
            if (shortWindow) {
                Row(
                    modifier = chrome.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.Center,
                ) {
                    if (showPill) Box(Modifier.weight(1f)) { pill() }
                    bar()
                }
            } else {
                Column(modifier = chrome, horizontalAlignment = Alignment.CenterHorizontally) {
                    pill()
                    bar()
                }
            }
        }
    }
}

private fun NavHostController.navigateToTab(route: String) {
    if (currentDestination?.route == route) return
    navigate(route) {
        popUpTo(graph.findStartDestination().id) { saveState = true }
        launchSingleTop = true
        restoreState = true
    }
}

private const val PageEnterMillis = 250
private const val PageExitMillis = 200

private fun AnimatedContentTransitionScope<NavBackStackEntry>.pageDirection(
    tabs: List<NavItem>,
    fallback: SlideDirection,
): SlideDirection {
    val from = tabs.indexOfFirst { it.route == initialState.destination.route }
    val to = tabs.indexOfFirst { it.route == targetState.destination.route }
    // Tab order gives peer destinations a direction in both LTR and RTL layouts.
    return when {
        from < 0 || to < 0 || from == to -> fallback
        to > from -> SlideDirection.Start
        else -> SlideDirection.End
    }
}

private fun AnimatedContentTransitionScope<NavBackStackEntry>.enterPage(
    tabs: List<NavItem>,
    direction: SlideDirection,
): EnterTransition =
    slideIntoContainer(pageDirection(tabs, direction), tween(PageEnterMillis)) +
        fadeIn(tween(PageEnterMillis))

private fun AnimatedContentTransitionScope<NavBackStackEntry>.exitPage(
    tabs: List<NavItem>,
    direction: SlideDirection,
): ExitTransition =
    slideOutOfContainer(pageDirection(tabs, direction), tween(PageExitMillis)) +
        fadeOut(tween(PageExitMillis))
