package com.schmitzkr.grimreader.ui.library

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import com.schmitzkr.grimreader.ui.adaptive.WindowWidth
import com.schmitzkr.grimreader.ui.adaptive.rememberWindowWidth
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.LibraryBooks
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.ListItem
import androidx.compose.material3.ListItemDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import com.schmitzkr.grimreader.core.model.Library
import com.schmitzkr.grimreader.data.BooksRepository
import com.schmitzkr.grimreader.data.DownloadManager
import com.schmitzkr.grimreader.data.NetworkMonitor
import com.schmitzkr.grimreader.ui.components.ErrorState
import com.schmitzkr.grimreader.ui.components.GrimCard
import com.schmitzkr.grimreader.ui.components.LoadingState
import com.schmitzkr.grimreader.ui.components.RefreshableContent
import com.schmitzkr.grimreader.ui.friendlyError
import com.schmitzkr.grimreader.ui.components.screenTitle
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import javax.inject.Inject

sealed interface LibrariesUiState {
    data object Loading : LibrariesUiState
    data class Error(val message: String) : LibrariesUiState
    data class Ready(val libraries: List<Library>, val refreshing: Boolean = false) : LibrariesUiState
}

@HiltViewModel
class LibrariesViewModel @Inject constructor(
    private val books: BooksRepository,
    downloads: DownloadManager,
    private val network: NetworkMonitor,
) : ViewModel() {
    val state = MutableStateFlow<LibrariesUiState>(LibrariesUiState.Loading)
    val hasDownloads = downloads.state
        .map { m -> m.values.any { it.isDone } }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), downloads.downloadedIds().isNotEmpty())

    init {
        load()
        viewModelScope.launch {
            network.networkChanged.collect {
                if (state.value is LibrariesUiState.Error) load(explicitRetry = true)
            }
        }
    }

    /** Pull-to-refresh: keep the list on screen and reload it in place. */
    fun refresh() {
        val current = state.value as? LibrariesUiState.Ready ?: return load(explicitRetry = true)
        state.value = current.copy(refreshing = true)
        viewModelScope.launch {
            books.resetBackoff()
            runCatching { books.librariesWithCounts() }
                .onSuccess { state.value = LibrariesUiState.Ready(it) }
                .onFailure { state.value = current.copy(refreshing = false) }
        }
    }

    fun load(explicitRetry: Boolean = false) {
        viewModelScope.launch {
            if (explicitRetry) books.resetBackoff()
            if (!network.isOnline.value) {
                state.value = LibrariesUiState.Error("No internet connection.")
                return@launch
            }
            state.value = LibrariesUiState.Loading
            runCatching { books.librariesWithCounts() }
                .onSuccess { state.value = LibrariesUiState.Ready(it) }
                .onFailure { state.value = LibrariesUiState.Error(friendlyError(it)) }
        }
    }
}

/**
 * The library list; an account with exactly one library goes straight into
 * it, since a list of one is a detour.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun LibrariesScreen(
    onOpenLibrary: (Long) -> Unit,
    onOpenBook: (Long) -> Unit,
    onOpenSearch: () -> Unit,
    onOpenDownloads: () -> Unit = {},
    vm: LibrariesViewModel = hiltViewModel(),
) {
    val state by vm.state.collectAsStateWithLifecycle()
    val hasDownloads by vm.hasDownloads.collectAsStateWithLifecycle()
    val twoPane = rememberWindowWidth() != WindowWidth.COMPACT
    when (val s = state) {
        LibrariesUiState.Loading -> LoadingState()
        is LibrariesUiState.Error -> ErrorState(
            s.message,
            onRetry = { vm.load(explicitRetry = true) },
            secondaryLabel = if (hasDownloads) "View downloads" else null,
            onSecondary = if (hasDownloads) onOpenDownloads else null,
        )
        is LibrariesUiState.Ready -> {
            val single = s.libraries.singleOrNull()
            if (single == null && twoPane && s.libraries.isNotEmpty()) {
                // Wide screens: the list on the left, the chosen library's grid beside it.
                var selected by rememberSaveable { mutableStateOf(s.libraries.first().id) }
                Row(Modifier.fillMaxSize()) {
                    LazyColumn(
                        Modifier.width(300.dp).fillMaxHeight().statusBarsPadding(),
                        contentPadding = PaddingValues(start = 16.dp, end = 8.dp, top = 12.dp, bottom = 160.dp),
                    ) {
                        item {
                            LibrariesHeader(onOpenSearch, Modifier.padding(bottom = 12.dp))
                        }
                        items(s.libraries, key = { it.id }) { library ->
                            val isSelected = library.id == selected
                            GrimCard(Modifier.padding(vertical = 6.dp)) {
                                ListItem(
                                    headlineContent = { Text(library.name) },
                                    supportingContent = library.bookCount.takeIf { it > 0 }?.let { { Text("$it books") } },
                                    leadingContent = { Icon(Icons.Outlined.LibraryBooks, null) },
                                    colors = ListItemDefaults.colors(
                                        containerColor = if (isSelected) MaterialTheme.colorScheme.secondaryContainer else Color.Transparent,
                                    ),
                                    modifier = Modifier.clickable { selected = library.id }.padding(4.dp),
                                )
                            }
                        }
                    }
                    Box(Modifier.weight(1f).fillMaxHeight()) {
                        val chosen = s.libraries.firstOrNull { it.id == selected } ?: s.libraries.first()
                        LibraryScreen(
                            libraryId = chosen.id,
                            onBack = null,
                            onOpenBook = onOpenBook,
                            titleOverride = chosen.name,
                            onOpenSearch = onOpenSearch,
                        )
                    }
                }
            } else if (single != null) {
                LibraryScreen(
                    libraryId = single.id,
                    onBack = null,
                    onOpenBook = onOpenBook,
                    titleOverride = single.name,
                    onOpenSearch = onOpenSearch,
                )
            } else {
                RefreshableContent(isRefreshing = s.refreshing, onRefresh = vm::refresh) {
                LazyColumn(
                    Modifier.fillMaxSize().statusBarsPadding(),
                    contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 12.dp, bottom = 160.dp),
                ) {
                    item {
                        LibrariesHeader(onOpenSearch, Modifier.padding(bottom = 12.dp))
                    }
                    items(s.libraries, key = { it.id }) { library ->
                        GrimCard(Modifier.padding(vertical = 6.dp)) {
                            ListItem(
                                headlineContent = { Text(library.name) },
                                supportingContent = library.bookCount.takeIf { it > 0 }?.let { { Text("$it books") } },
                                leadingContent = { Icon(Icons.Outlined.LibraryBooks, null) },
                                colors = ListItemDefaults.colors(containerColor = Color.Transparent),
                                modifier = Modifier
                                    .clickable { onOpenLibrary(library.id) }
                                    .padding(4.dp),
                            )
                        }
                    }
                }
                }
            }
        }
    }
}

@Composable
private fun LibrariesHeader(onOpenSearch: () -> Unit, modifier: Modifier = Modifier) {
    Row(modifier, verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f)) {
            Text(
                "THE STACKS",
                style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Text("Libraries", style = MaterialTheme.typography.headlineMedium, modifier = Modifier.screenTitle())
        }
        IconButton(onClick = onOpenSearch) { Icon(Icons.Rounded.Search, "Search") }
    }
}
