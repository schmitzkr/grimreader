package com.schmitzkr.grimreader.ui.components

import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.DownloadDone
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Snackbar
import androidx.compose.material3.SnackbarDuration
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.ripple
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import coil3.compose.AsyncImage
import com.schmitzkr.grimreader.R
import com.schmitzkr.grimreader.core.model.Book
import com.schmitzkr.grimreader.ui.adaptive.WindowWidth
import com.schmitzkr.grimreader.ui.adaptive.rememberWindowWidth

/** Marks a screen's title as a heading, so a screen reader can jump to it. */
fun Modifier.screenTitle(): Modifier = semantics { heading() }

/** Small uppercase, letter-spaced heading above each section. */
@Composable
fun SectionLabel(text: String, modifier: Modifier = Modifier, trailing: (@Composable () -> Unit)? = null) {
    Row(
        modifier = modifier.padding(horizontal = 16.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            text.uppercase(),
            style = MaterialTheme.typography.labelMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.weight(1f, fill = false),
        )
        trailing?.let { Spacer(Modifier.width(6.dp)); it() }
    }
}

/** A button in the corner of a cover, for something other than opening the book's page. */
data class CoverAction(val icon: ImageVector, val label: String, val onClick: () -> Unit)

@Composable
private fun CoverActionButton(action: CoverAction, modifier: Modifier = Modifier) {
    // The touch area is larger than the circle, so a near miss doesn't open the book's page.
    Box(
        modifier
            .size(48.dp)
            .clickable(
                interactionSource = null,
                indication = ripple(bounded = false, radius = 24.dp),
                role = Role.Button,
                onClick = action.onClick,
            ),
        contentAlignment = Alignment.Center,
    ) {
        Surface(
            shape = CircleShape,
            color = MaterialTheme.colorScheme.primary,
            contentColor = MaterialTheme.colorScheme.onPrimary,
            shadowElevation = 3.dp,
        ) {
            Icon(action.icon, action.label, Modifier.padding(7.dp).size(20.dp))
        }
    }
}

/** A cover with rounded corners, a progress hairline while started and a tick when finished. */
@Composable
fun BookCover(
    book: Book,
    coverUrl: String,
    modifier: Modifier = Modifier,
    cornerRadius: Int = 12,
    showProgress: Boolean = true,
    fallbackUrl: String? = null,
    offlineCoverUrl: String? = null,
    downloaded: Boolean = false,
    action: CoverAction? = null,
) {
    val shape = RoundedCornerShape(cornerRadius.dp)
    // Try the primary URL, then an audiobook's plain book cover if any, then
    // the downloaded local copy if the remote requests fail.
    val urls = remember(coverUrl, fallbackUrl, offlineCoverUrl) {
        listOfNotNull(coverUrl, fallbackUrl, offlineCoverUrl).distinct()
    }
    var index by remember(urls) { mutableIntStateOf(0) }
    Box(
        modifier
            .aspectRatio(book.coverAspectRatio)
            .clip(shape)
            .background(MaterialTheme.colorScheme.surfaceContainerHigh),
    ) {
        AsyncImage(
            model = urls[index],
            contentDescription = null,
            contentScale = ContentScale.Crop,
            onError = { if (index + 1 < urls.size) index++ },
            modifier = Modifier.fillMaxSize(),
        )
        if (downloaded) Box(
            Modifier
                .align(Alignment.TopEnd)
                .padding(6.dp)
                .size(22.dp)
                .background(Color.Black.copy(alpha = 0.55f), CircleShape),
            contentAlignment = Alignment.Center,
        ) {
            Icon(Icons.Rounded.DownloadDone, null, tint = Color.White, modifier = Modifier.size(14.dp))
        }
        action?.let { CoverActionButton(it, Modifier.align(Alignment.BottomEnd).padding(bottom = 2.dp)) }
        if (!showProgress) return@Box
        val progress = book.normalizedReadProgress
        when {
            book.isFinished -> Box(
                Modifier
                    .align(Alignment.BottomStart)
                    .padding(6.dp)
                    .size(22.dp)
                    .background(MaterialTheme.colorScheme.primary, CircleShape),
                contentAlignment = Alignment.Center,
            ) {
                Icon(Icons.Rounded.Check, null, tint = MaterialTheme.colorScheme.onPrimary, modifier = Modifier.size(14.dp))
            }
            progress != null && progress > 0 && progress < 1 -> LinearProgressIndicator(
                progress = { progress.toFloat() },
                modifier = Modifier
                    .align(Alignment.BottomCenter)
                    .fillMaxWidth()
                    .height(4.dp),
                trackColor = Color.Black.copy(alpha = 0.35f),
                drawStopIndicator = {},
            )
        }
    }
}

/** A cover with title and author underneath, the tile every grid and row uses. */
@Composable
fun BookTile(
    book: Book,
    coverUrl: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    fallbackUrl: String? = null,
    offlineCoverUrl: String? = null,
    downloaded: Boolean = false,
    showSubtitle: Boolean = false,
    action: CoverAction? = null,
) {
    val progress = book.normalizedReadProgress
    val state = listOfNotNull(
        if (book.isFinished) "Finished" else progress?.takeIf { it > 0 }?.let { "${(it * 100).toInt()}% read" },
        if (downloaded) "Downloaded" else null,
    ).joinToString(", ")
    Column(
        modifier
            .clickable(onClick = onClick, role = Role.Button)
            .semantics(mergeDescendants = true) { if (state.isNotEmpty()) stateDescription = state },
    ) {
        BookCover(book, coverUrl, Modifier.fillMaxWidth(), fallbackUrl = fallbackUrl, offlineCoverUrl = offlineCoverUrl, downloaded = downloaded, action = action)
        Spacer(Modifier.height(6.dp))
        Text(
            book.title,
            style = MaterialTheme.typography.bodyMedium,
            fontWeight = FontWeight.Medium,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
        )
        if (showSubtitle) book.displaySubtitle?.let {
            Text(
                it,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
        val author = book.authors.firstOrNull()
        if (!author.isNullOrBlank()) {
            Text(
                author,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}

/** A sideways-scrolling row of covers. */
@Composable
fun BookRow(
    books: List<Book>,
    coverUrl: (Book) -> String,
    onOpen: (Long) -> Unit,
    fallbackUrl: (Book) -> String?,
    offlineCoverUrl: (Book) -> String?,
    downloadedIds: Set<Long>,
    horizontalPadding: Dp = 16.dp,
    action: (Book) -> CoverAction? = { null },
) {
    val wide = rememberWindowWidth() == WindowWidth.EXPANDED
    LazyRow(
        contentPadding = PaddingValues(horizontal = horizontalPadding),
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        items(books, key = { it.id }) { book ->
            BookTile(
                book,
                coverUrl(book),
                onClick = { onOpen(book.id) },
                modifier = Modifier.width(
                    if (book.isAudiobook) (if (wide) 160.dp else 132.dp) else (if (wide) 136.dp else 112.dp),
                ),
                fallbackUrl = fallbackUrl(book),
                offlineCoverUrl = offlineCoverUrl(book),
                downloaded = book.id in downloadedIds,
                action = action(book),
            )
        }
    }
}

@Composable
fun BookGrid(
    books: List<Book>,
    coverUrl: (Book) -> String,
    onOpen: (Long) -> Unit,
    modifier: Modifier = Modifier,
    contentPadding: PaddingValues = PaddingValues(16.dp),
    fallbackUrl: ((Book) -> String?)? = null,
    offlineCoverUrl: ((Book) -> String?)? = null,
    downloadedIds: Set<Long> = emptySet(),
    /** Only servers from 3.6.0 send subtitles in lists. */
    showSubtitles: Boolean = false,
) {
    LazyVerticalGrid(
        columns = GridCells.Adaptive(minSize = 120.dp),
        modifier = modifier,
        contentPadding = contentPadding,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
        verticalArrangement = Arrangement.spacedBy(16.dp),
    ) {
        items(books, key = { it.id }) { book ->
            BookTile(
                book,
                coverUrl(book),
                onClick = { onOpen(book.id) },
                fallbackUrl = fallbackUrl?.invoke(book),
                offlineCoverUrl = offlineCoverUrl?.invoke(book),
                downloaded = book.id in downloadedIds,
                showSubtitle = showSubtitles,
            )
        }
    }
}

/** Filled with the accent when selected, a hairline outline otherwise. */
@Composable
fun FilterPill(
    label: String,
    selected: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    icon: ImageVector? = null,
    count: Int? = null,
) {
    val scheme = MaterialTheme.colorScheme
    val fg = if (selected) scheme.onPrimary else scheme.onSurface
    Surface(
        selected = selected,
        onClick = onClick,
        shape = CircleShape,
        color = if (selected) scheme.primary else Color.Transparent,
        border = androidx.compose.foundation.BorderStroke(1.dp, if (selected) scheme.primary else scheme.outlineVariant),
        modifier = modifier,
    ) {
        Row(
            Modifier
                .padding(horizontal = 14.dp, vertical = 8.dp)
                .semantics(mergeDescendants = true) {
                    contentDescription = if (count != null) "$label, $count books" else label
                },
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            icon?.let { Icon(it, null, tint = fg, modifier = Modifier.size(16.dp)) }
            Text(label, style = MaterialTheme.typography.labelLarge, color = fg)
            count?.let {
                Text(
                    "$it",
                    style = MaterialTheme.typography.labelLarge,
                    color = fg.copy(alpha = 0.7f),
                    fontWeight = FontWeight.Normal,
                )
            }
        }
    }
}

/** The app mascot. Full-colour pixel art, so never tint it. */
@Composable
fun ReaperArt(size: Dp, modifier: Modifier = Modifier) {
    Image(painterResource(R.drawable.reaper), null, modifier.size(size))
}

@Composable
fun EmptyState(message: String, modifier: Modifier = Modifier, icon: ImageVector? = null, art: Boolean = false) {
    Column(
        modifier.fillMaxSize().padding(32.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center,
    ) {
        if (art) {
            ReaperArt(120.dp)
            Spacer(Modifier.height(12.dp))
        } else icon?.let {
            Icon(it, null, tint = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.size(40.dp))
            Spacer(Modifier.height(12.dp))
        }
        Text(
            message,
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            textAlign = androidx.compose.ui.text.style.TextAlign.Center,
        )
    }
}

@Composable
fun ErrorState(
    message: String,
    onRetry: () -> Unit,
    modifier: Modifier = Modifier,
    secondaryLabel: String? = null,
    onSecondary: (() -> Unit)? = null,
) {
    Column(
        modifier.fillMaxSize().padding(32.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center,
    ) {
        Text(message, style = MaterialTheme.typography.bodyMedium, textAlign = androidx.compose.ui.text.style.TextAlign.Center)
        Spacer(Modifier.height(12.dp))
        Button(onClick = onRetry) { Text("Retry") }
        if (secondaryLabel != null && onSecondary != null) {
            Spacer(Modifier.height(8.dp))
            androidx.compose.material3.OutlinedButton(onClick = onSecondary) { Text(secondaryLabel) }
        }
    }
}

@Composable
fun LoadingState(modifier: Modifier = Modifier) {
    Box(modifier.fillMaxSize(), contentAlignment = Alignment.Center) { CircularProgressIndicator() }
}

/**
 * A message with an OK button in the accent, at a tone that reads on the
 * snackbar's inverse surface. Shown through a [SnackbarHost] so a screen
 * reader announces it and it leaves by itself after a while; [onDismiss]
 * runs either way.
 */
@Composable
fun MessageSnackbar(message: String, onDismiss: () -> Unit, modifier: Modifier = Modifier) {
    val host = remember { SnackbarHostState() }
    val dismissed by rememberUpdatedState(onDismiss)
    LaunchedEffect(message) {
        // Returns once the message times out or OK is tapped. Leaving the
        // screen cancels it instead, and then nothing is dismissed.
        host.showSnackbar(message, actionLabel = "OK", duration = SnackbarDuration.Long)
        dismissed()
    }
    SnackbarHost(host, modifier) { data ->
        Snackbar(
            action = {
                TextButton(
                    onClick = data::performAction,
                    colors = ButtonDefaults.textButtonColors(contentColor = MaterialTheme.colorScheme.inversePrimary),
                ) { Text(data.visuals.actionLabel ?: "OK") }
            },
        ) { Text(data.visuals.message) }
    }
}

/** A rounded card on the next surface step with a hairline border. */
@Composable
fun GrimCard(modifier: Modifier = Modifier, content: @Composable () -> Unit) {
    Box(
        modifier
            .clip(MaterialTheme.shapes.medium)
            .background(MaterialTheme.colorScheme.surfaceContainerHigh)
            .border(1.dp, MaterialTheme.colorScheme.outlineVariant, MaterialTheme.shapes.medium),
    ) { content() }
}
