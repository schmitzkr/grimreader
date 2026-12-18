package com.schmitzkr.grimreader.ui.player

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Bedtime
import androidx.compose.material.icons.outlined.BookmarkBorder
import androidx.compose.material.icons.outlined.ErrorOutline
import androidx.compose.material.icons.outlined.FormatListBulleted
import androidx.compose.material.icons.outlined.Speed
import androidx.compose.material.icons.rounded.Forward30
import androidx.compose.material.icons.rounded.KeyboardArrowDown
import androidx.compose.material.icons.rounded.Pause
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.Replay30
import androidx.compose.material.icons.rounded.SkipNext
import androidx.compose.material.icons.rounded.SkipPrevious
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledIconButton
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.IconButtonDefaults
import androidx.compose.material3.ListItem
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Slider
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import android.os.Build
import androidx.compose.ui.draw.blur
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import coil3.compose.AsyncImage
import com.schmitzkr.grimreader.playback.PlayerController
import com.schmitzkr.grimreader.ui.components.BusyIndicator
import com.schmitzkr.grimreader.ui.formatClock
import com.schmitzkr.grimreader.ui.formatShort
import com.schmitzkr.grimreader.ui.formatSpeed
import com.schmitzkr.grimreader.ui.components.screenTitle
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlin.math.roundToInt
import javax.inject.Inject

@HiltViewModel
class PlayerViewModel @Inject constructor(val player: PlayerController) : ViewModel()

private val speedSteps = listOf(0.75f, 1f, 1.25f, 1.5f, 1.75f, 2f, 2.5f, 3f)
private val sleepPresets = listOf(15, 30, 45, 60)

@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
fun PlayerScreen(onBack: () -> Unit, vm: PlayerViewModel = hiltViewModel()) {
    val state by vm.player.state.collectAsStateWithLifecycle()
    val player = vm.player
    var sheet by remember { mutableStateOf<String?>(null) }
    var dragging by remember { mutableStateOf<Float?>(null) }

    BoxWithConstraints(Modifier.fillMaxSize().statusBarsPadding().navigationBarsPadding()) {
        val landscape = maxWidth > maxHeight
        val artwork: @Composable (Modifier) -> Unit = { mod ->
            Box(
                mod
                    .shadow(24.dp, RoundedCornerShape(20.dp))
                    .clip(RoundedCornerShape(20.dp))
                    .background(MaterialTheme.colorScheme.surfaceContainerHigh),
            ) {
                state.artworkUrl?.let { CoverArt(it) }
            }
        }
        val controls: @Composable ColumnScope.() -> Unit = {
            state.currentChapterIndex?.let { i ->
                Text(
                    "CHAPTER ${i + 1} · ${state.chapters[i].title}".uppercase(),
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            Text(
                state.title,
                style = MaterialTheme.typography.headlineMedium,
                modifier = Modifier.screenTitle(),
                textAlign = TextAlign.Center,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
            Text(
                state.artist,
                style = MaterialTheme.typography.bodyLarge,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Spacer(Modifier.height(20.dp))
            val fraction = dragging ?: state.progress
            Slider(
                value = fraction,
                onValueChange = { dragging = it },
                onValueChangeFinished = {
                    dragging?.let { player.seekToAbsolute((it * state.durationMs).toLong()) }
                    dragging = null
                },
                modifier = Modifier.fillMaxWidth().semantics {
                    contentDescription = "Position"
                    stateDescription =
                        "${formatClock((fraction * state.durationMs).toLong())} of ${formatClock(state.durationMs)}"
                },
            )
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                Text(formatClock((fraction * state.durationMs).toLong()), style = MaterialTheme.typography.bodySmall)
                Text("-${formatClock(((1 - fraction) * state.durationMs).toLong())}", style = MaterialTheme.typography.bodySmall)
            }
            Spacer(Modifier.height(16.dp))
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                IconButton(onClick = player::previousTrack, enabled = state.trackCount > 1) {
                    Icon(Icons.Rounded.SkipPrevious, "Previous track", Modifier.size(28.dp))
                }
                IconButton(onClick = player::rewind) { Icon(Icons.Rounded.Replay30, "Back 30 seconds", Modifier.size(36.dp)) }
                FilledIconButton(
                    onClick = player::togglePlayPause,
                    modifier = Modifier.size(76.dp),
                    shape = CircleShape,
                    colors = IconButtonDefaults.filledIconButtonColors(),
                ) {
                    if (state.loading) BusyIndicator(
                        Modifier.size(28.dp),
                        color = MaterialTheme.colorScheme.onPrimary,
                        description = "Buffering",
                    )
                    else Icon(
                        if (state.playing) Icons.Rounded.Pause else Icons.Rounded.PlayArrow,
                        if (state.playing) "Pause" else "Play",
                        Modifier.size(40.dp),
                    )
                }
                IconButton(onClick = player::fastForward) { Icon(Icons.Rounded.Forward30, "Forward 30 seconds", Modifier.size(36.dp)) }
                IconButton(onClick = player::nextTrack, enabled = state.trackCount > 1) {
                    Icon(Icons.Rounded.SkipNext, "Next track", Modifier.size(28.dp))
                }
            }
            state.error?.let { error ->
                Spacer(Modifier.height(16.dp))
                PlaybackError(error, onRetry = state.errorBookId?.let { id -> { player.play(id) } })
            }
        }
        val actions: @Composable () -> Unit = {
            Row(Modifier.fillMaxWidth().padding(bottom = 12.dp), horizontalArrangement = Arrangement.SpaceEvenly) {
                BottomAction(
                    Icons.Outlined.Speed,
                    formatSpeed(state.speed),
                    description = "Playback speed, ${formatSpeed(state.speed)}",
                ) { sheet = "speed" }
                BottomAction(
                    Icons.Outlined.Bedtime,
                    state.sleepRemainingMs?.let { if (state.sleepAtChapterEnd) "Chapter end" else formatShort(it) } ?: "Sleep",
                ) { sheet = "sleep" }
                BottomAction(Icons.Outlined.FormatListBulleted, "Chapters", enabled = state.chapters.isNotEmpty()) { sheet = "chapters" }
                BottomAction(Icons.Outlined.BookmarkBorder, "Bookmarks") { sheet = "bookmarks" }
            }
        }

        if (landscape) {
            // Wider than tall: the artwork takes the left half at the full available height and
            // the controls scroll in the right half, so nothing is pushed off-screen.
            Row(Modifier.fillMaxSize().padding(horizontal = 24.dp), verticalAlignment = Alignment.CenterVertically) {
                Box(Modifier.weight(1f).fillMaxHeight()) {
                    IconButton(onClick = onBack, modifier = Modifier.align(Alignment.TopStart)) {
                        Icon(Icons.Rounded.KeyboardArrowDown, "Close")
                    }
                    BoxWithConstraints(Modifier.fillMaxSize().padding(vertical = 8.dp), contentAlignment = Alignment.Center) {
                        artwork(Modifier.size(minOf(maxWidth * 0.9f, maxHeight)))
                    }
                }
                Spacer(Modifier.width(24.dp))
                Column(
                    Modifier.weight(1f).fillMaxHeight().verticalScroll(rememberScrollState()),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.Center,
                ) {
                    controls()
                    Spacer(Modifier.height(8.dp))
                    actions()
                }
            }
        } else {
            Column(Modifier.fillMaxSize().padding(horizontal = 24.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                Row(Modifier.fillMaxWidth()) {
                    IconButton(onClick = onBack) { Icon(Icons.Rounded.KeyboardArrowDown, "Close") }
                }
                // The artwork is sized by the smaller of 72% of the width and the room left over.
                BoxWithConstraints(Modifier.weight(1f).fillMaxWidth(), contentAlignment = Alignment.Center) {
                    artwork(Modifier.size(minOf(maxWidth * 0.72f, maxHeight)))
                }
                Spacer(Modifier.height(28.dp))
                controls()
                Spacer(Modifier.height(16.dp))
                actions()
            }
        }
    }

    when (sheet) {
        "speed" -> ModalBottomSheet(onDismissRequest = { sheet = null }) {
            Column(Modifier.padding(horizontal = 24.dp, vertical = 8.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                Text("Playback speed", style = MaterialTheme.typography.titleMedium)
                Text(formatSpeed(state.speed), style = MaterialTheme.typography.headlineMedium)
                Slider(
                    value = state.speed.coerceIn(0.5f, 3f),
                    onValueChange = { player.setSpeed((it * 20).roundToInt() / 20f) },
                    valueRange = 0.5f..3f,
                    steps = 24,
                    modifier = Modifier.semantics {
                        contentDescription = "Playback speed"
                        stateDescription = formatSpeed(state.speed)
                    },
                )
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.padding(bottom = 24.dp)) {
                    speedSteps.forEach { preset ->
                        FilterChip(
                            selected = kotlin.math.abs(preset - state.speed) < 0.01f,
                            onClick = { player.setSpeed(preset) },
                            label = { Text(formatSpeed(preset), maxLines = 1, softWrap = false) },
                        )
                    }
                }
            }
        }
        "sleep" -> ModalBottomSheet(onDismissRequest = { sheet = null }) {
            Column(Modifier.padding(bottom = 24.dp)) {
                Text("Sleep timer", style = MaterialTheme.typography.titleMedium, modifier = Modifier.padding(24.dp, 8.dp))
                ListItem(
                    headlineContent = { Text("End of chapter") },
                    supportingContent = {
                        Text(
                            state.currentChapterIndex?.let { "Stops where \"${state.chapters[it].title}\" ends" }
                                ?: if (state.trackCount > 1) "Stops at the end of this track" else "Stops at the end of the book",
                        )
                    },
                    modifier = Modifier.clickableRow { if (player.startSleepAtChapterEnd()) sheet = null },
                )
                sleepPresets.forEach { minutes ->
                    ListItem(
                        headlineContent = { Text("$minutes minutes") },
                        modifier = Modifier.clickableRow { player.startSleepTimer(minutes * 60_000L); sheet = null },
                    )
                }
                if (state.sleepRemainingMs != null) {
                    TextButton(onClick = { player.cancelSleepTimer(); sheet = null }, modifier = Modifier.padding(horizontal = 16.dp)) {
                        Text("Cancel timer")
                    }
                }
            }
        }
        "bookmarks" -> ModalBottomSheet(onDismissRequest = { sheet = null }) {
            BookmarksSheetContent(state = state, onSeek = { player.seekToAbsolute(it); sheet = null })
        }
        "chapters" -> ModalBottomSheet(onDismissRequest = { sheet = null }) {
            val current = state.currentChapterIndex
            LazyColumn(Modifier.fillMaxWidth().padding(bottom = 24.dp)) {
                itemsIndexed(state.chapters) { index, chapter ->
                    ListItem(
                        headlineContent = {
                            Text(
                                chapter.title,
                                fontWeight = if (index == current) FontWeight.Bold else FontWeight.Normal,
                                color = if (index == current) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurface,
                            )
                        },
                        trailingContent = { Text(formatShort(chapter.durationMs)) },
                        modifier = Modifier.clickableRow { player.seekToChapter(chapter); sheet = null },
                    )
                }
            }
        }
    }
}

/**
 * The whole cover, never cropped. Square audiobook art fills the square; a
 * portrait ebook cover sits centred over a blurred, dimmed copy of itself.
 * Compose blurs only on Android 12+, so earlier versions keep the plain
 * surface behind it. The backdrop is scaled up so the blur's soft edges
 * fall outside the clip.
 */
@Composable
private fun CoverArt(url: String) {
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
        AsyncImage(
            url,
            contentDescription = null,
            contentScale = ContentScale.Crop,
            modifier = Modifier
                .fillMaxSize()
                .graphicsLayer { scaleX = 1.2f; scaleY = 1.2f }
                .blur(28.dp),
        )
        Box(Modifier.fillMaxSize().background(Color.Black.copy(alpha = 0.3f)))
    }
    AsyncImage(url, contentDescription = null, contentScale = ContentScale.Fit, modifier = Modifier.fillMaxSize())
}

/** Why the book is not playing, announced as it appears, with a retry when there is a book to retry. */
@Composable
private fun PlaybackError(message: String, onRetry: (() -> Unit)?) {
    Surface(
        color = MaterialTheme.colorScheme.errorContainer,
        contentColor = MaterialTheme.colorScheme.onErrorContainer,
        shape = MaterialTheme.shapes.medium,
        modifier = Modifier.fillMaxWidth().semantics { liveRegion = LiveRegionMode.Polite },
    ) {
        Row(Modifier.padding(start = 16.dp, end = 8.dp, top = 8.dp, bottom = 8.dp), verticalAlignment = Alignment.CenterVertically) {
            Icon(Icons.Outlined.ErrorOutline, contentDescription = null)
            Spacer(Modifier.width(12.dp))
            Text(message, style = MaterialTheme.typography.bodyMedium, modifier = Modifier.weight(1f))
            if (onRetry != null) {
                TextButton(
                    onClick = onRetry,
                    colors = ButtonDefaults.textButtonColors(contentColor = MaterialTheme.colorScheme.onErrorContainer),
                ) { Text("Try again") }
            }
        }
    }
}

@Composable
private fun BottomAction(
    icon: androidx.compose.ui.graphics.vector.ImageVector,
    label: String,
    enabled: Boolean = true,
    description: String? = null,
    onClick: () -> Unit,
) {
    val tint = if (enabled) MaterialTheme.colorScheme.onSurfaceVariant else MaterialTheme.colorScheme.outline
    // The whole icon-plus-label column is one tap target and one accessibility node.
    Column(
        horizontalAlignment = Alignment.CenterHorizontally,
        modifier = Modifier
            .clip(MaterialTheme.shapes.small)
            .clickable(enabled = enabled, role = Role.Button, onClick = onClick)
            .padding(horizontal = 12.dp, vertical = 6.dp)
            .semantics(mergeDescendants = true) { if (description != null) contentDescription = description },
    ) {
        Icon(icon, contentDescription = null, tint = tint)
        Text(label, style = MaterialTheme.typography.labelSmall, color = tint)
    }
}

private fun Modifier.clickableRow(onClick: () -> Unit): Modifier = this.clickable(onClick = onClick)
