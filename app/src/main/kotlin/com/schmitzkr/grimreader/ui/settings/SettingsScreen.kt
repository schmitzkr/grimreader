package com.schmitzkr.grimreader.ui.settings

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import androidx.browser.customtabs.CustomTabsIntent
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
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
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.ListItem
import androidx.compose.material3.ListItemDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.SegmentedButton
import androidx.compose.material3.SegmentedButtonDefaults
import androidx.compose.material3.SingleChoiceSegmentedButtonRow
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.LinkAnnotation
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextLinkStyles
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.text.withLink
import androidx.compose.ui.unit.dp
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import com.schmitzkr.grimreader.BuildConfig
import com.schmitzkr.grimreader.data.AuthRepository
import com.schmitzkr.grimreader.data.DownloadManager
import com.schmitzkr.grimreader.data.NetworkMonitor
import com.schmitzkr.grimreader.data.Release
import com.schmitzkr.grimreader.data.Settings
import com.schmitzkr.grimreader.data.ThemeMode
import com.schmitzkr.grimreader.data.UpdateRepository
import com.schmitzkr.grimreader.data.UpdateState
import com.schmitzkr.grimreader.ui.adaptive.ReadableWidth
import com.schmitzkr.grimreader.ui.components.GrimCard
import com.schmitzkr.grimreader.ui.components.ReaperArt
import com.schmitzkr.grimreader.ui.components.SectionLabel
import com.schmitzkr.grimreader.ui.formatBytes
import com.schmitzkr.grimreader.ui.theme.Accent
import com.schmitzkr.grimreader.ui.theme.isDarkTheme
import com.schmitzkr.grimreader.ui.theme.onColorFor
import com.schmitzkr.grimreader.ui.theme.resolveColor
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import javax.inject.Inject

@HiltViewModel
class SettingsViewModel @Inject constructor(
    private val auth: AuthRepository,
    private val settings: Settings,
    private val updates: UpdateRepository,
    downloads: DownloadManager,
    private val network: NetworkMonitor,
) : ViewModel() {
    val downloadStates = downloads.state
    val user = auth.currentUser
    val online = network.isOnline
    val latestRelease = updates.latest
    val updateState = updates.state

    fun checkForUpdates() = viewModelScope.launch { updates.check() }

    fun installUpdate(release: Release) = viewModelScope.launch { updates.install(release) }

    /** The What's New sheet needs the latest release even when no check was due. */
    fun ensureLatestKnown() = viewModelScope.launch {
        if (updates.latest.value == null && network.isOnline.value) updates.check()
    }

    val serverUrl = settings.serverUrl.stateIn(viewModelScope, SharingStarted.Eagerly, null)
    val themeMode =
        settings.themeMode.stateIn(viewModelScope, SharingStarted.Eagerly, ThemeMode.SYSTEM)
    val accent = settings.accent.stateIn(viewModelScope, SharingStarted.Eagerly, "violet")
    val oledBlack = settings.oledBlack.stateIn(viewModelScope, SharingStarted.Eagerly, false)
    val autoRewind = settings.autoRewind.stateIn(viewModelScope, SharingStarted.Eagerly, true)
    val shakeToReset = settings.shakeToReset.stateIn(viewModelScope, SharingStarted.Eagerly, true)
    val volumeKeyPaging =
        settings.volumeKeyPaging.stateIn(viewModelScope, SharingStarted.Eagerly, true)
    val volumeKeyReverse =
        settings.volumeKeyReverse.stateIn(viewModelScope, SharingStarted.Eagerly, false)
    val keepScreenOn = settings.keepScreenOn.stateIn(viewModelScope, SharingStarted.Eagerly, true)
    val homeUpNext = settings.homeUpNext.stateIn(viewModelScope, SharingStarted.Eagerly, true)
    val homeRecentlyFinished =
        settings.homeRecentlyFinished.stateIn(viewModelScope, SharingStarted.Eagerly, true)
    val showDownloadsTab =
        settings.showDownloadsTab.stateIn(viewModelScope, SharingStarted.Eagerly, false)

    fun setThemeMode(mode: ThemeMode) = viewModelScope.launch { settings.setThemeMode(mode) }
    fun setAccent(accent: Accent) =
        viewModelScope.launch { settings.setAccent(accent.name.lowercase()) }

    fun setOledBlack(on: Boolean) = viewModelScope.launch { settings.setOledBlack(on) }
    fun setAutoRewind(on: Boolean) = viewModelScope.launch { settings.setAutoRewind(on) }
    fun setShakeToReset(on: Boolean) = viewModelScope.launch { settings.setShakeToReset(on) }
    fun setVolumeKeyPaging(on: Boolean) = viewModelScope.launch { settings.setVolumeKeyPaging(on) }
    fun setVolumeKeyReverse(on: Boolean) =
        viewModelScope.launch { settings.setVolumeKeyReverse(on) }

    fun setKeepScreenOn(on: Boolean) = viewModelScope.launch { settings.setKeepScreenOn(on) }
    fun setHomeUpNext(on: Boolean) = viewModelScope.launch { settings.setHomeUpNext(on) }
    fun setHomeRecentlyFinished(on: Boolean) =
        viewModelScope.launch { settings.setHomeRecentlyFinished(on) }

    fun setShowDownloadsTab(on: Boolean) =
        viewModelScope.launch { settings.setShowDownloadsTab(on) }

    fun signOut() = viewModelScope.launch { auth.signOut() }
    fun changeServer() = viewModelScope.launch { auth.changeServer() }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SettingsScreen(
    onOpenStats: () -> Unit,
    onOpenDownloads: () -> Unit,
    vm: SettingsViewModel = hiltViewModel()
) {
    val user by vm.user.collectAsStateWithLifecycle()
    val online by vm.online.collectAsStateWithLifecycle()
    val serverUrl by vm.serverUrl.collectAsStateWithLifecycle()
    val themeMode by vm.themeMode.collectAsStateWithLifecycle()
    val accent by vm.accent.collectAsStateWithLifecycle()
    val oled by vm.oledBlack.collectAsStateWithLifecycle()
    val autoRewind by vm.autoRewind.collectAsStateWithLifecycle()
    val shakeToReset by vm.shakeToReset.collectAsStateWithLifecycle()
    val volumeKeyPaging by vm.volumeKeyPaging.collectAsStateWithLifecycle()
    val volumeKeyReverse by vm.volumeKeyReverse.collectAsStateWithLifecycle()
    val keepScreenOn by vm.keepScreenOn.collectAsStateWithLifecycle()
    val homeUpNext by vm.homeUpNext.collectAsStateWithLifecycle()
    val homeRecentlyFinished by vm.homeRecentlyFinished.collectAsStateWithLifecycle()
    val showDownloadsTab by vm.showDownloadsTab.collectAsStateWithLifecycle()
    var confirm by remember { mutableStateOf<String?>(null) }
    var whatsNew by remember { mutableStateOf(false) }
    val context = LocalContext.current
    LaunchedEffect(Unit) { vm.ensureLatestKnown() }

    ReadableWidth {
        LazyColumn(
            Modifier
                .fillMaxSize()
                .statusBarsPadding(),
            contentPadding = PaddingValues(
                start = 16.dp,
                end = 16.dp,
                top = 12.dp,
                bottom = 160.dp
            ),
        ) {
            item {
                Text(
                    "Settings",
                    style = MaterialTheme.typography.headlineMedium,
                    modifier = Modifier.padding(bottom = 8.dp)
                )
            }

            item { SectionLabel("Account", Modifier.padding(0.dp)) }
            item {
                GrimCard(Modifier.fillMaxWidth()) {
                    Column {
                        Item(
                            title = user?.displayName ?: "Signed in",
                            subtitle = listOfNotNull(
                                user?.username?.takeIf { it != user?.displayName },
                                user?.email,
                                if (user?.signedInWithSso == true) "Signed in with SSO" else null,
                            ).joinToString(" · ")
                                .ifEmpty { if (online) "Loading account…" else "Offline" },
                        )
                        HorizontalDivider()
                        Item(title = "Server", subtitle = serverUrl ?: "Not set")
                        HorizontalDivider()
                        Item(
                            "Your stats",
                            "Streaks, this week's listening and reading, books in progress",
                            onOpenStats
                        )
                    }
                }
            }

            item { SectionLabel("Appearance", Modifier.padding(0.dp)) }
            item {
                GrimCard(Modifier.fillMaxWidth()) {
                    Column(Modifier.padding(16.dp)) {
                        SingleChoiceSegmentedButtonRow(Modifier.fillMaxWidth()) {
                            ThemeMode.entries.forEachIndexed { i, mode ->
                                SegmentedButton(
                                    selected = themeMode == mode,
                                    onClick = { vm.setThemeMode(mode) },
                                    shape = SegmentedButtonDefaults.itemShape(
                                        i,
                                        ThemeMode.entries.size
                                    ),
                                    icon = {},
                                ) {
                                    Text(
                                        mode.name.lowercase().replaceFirstChar { it.uppercase() })
                                }
                            }
                        }
                        Text(
                            "Accent",
                            style = MaterialTheme.typography.bodyMedium,
                            modifier = Modifier.padding(top = 16.dp, bottom = 8.dp)
                        )
                        val supportsSystemAccent = Build.VERSION.SDK_INT >= Build.VERSION_CODES.S
                        val savedAccent = Accent.byName(accent)
                        val selectedAccent =
                            if (savedAccent == Accent.SYSTEM && !supportsSystemAccent) Accent.VIOLET else savedAccent
                        val accentOptions =
                            Accent.entries.filter { supportsSystemAccent || it != Accent.SYSTEM }
                        val dark = themeMode.isDarkTheme()
                        val dividerThickness = 2.dp
                        val dividerPadding = 6.dp
                        val dividerWidth = if (supportsSystemAccent) dividerThickness + dividerPadding * 2 else 0.dp
                        Row(
                            Modifier
                                .widthIn(max = 48.dp * accentOptions.size + dividerWidth)
                                .fillMaxWidth()
                                .selectableGroup(),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            accentOptions.forEach { option ->
                                val selected = option == selectedAccent
                                val color = option.resolveColor(dark)
                                Box(
                                    Modifier
                                        .weight(1f)
                                        .height(48.dp)
                                        .selectable(
                                            selected = selected,
                                            role = Role.RadioButton
                                        ) { vm.setAccent(option) }
                                        .semantics { contentDescription = option.label },
                                    contentAlignment = Alignment.Center,
                                ) {
                                    Box(
                                        Modifier
                                            .padding(horizontal = 2.dp)
                                            .widthIn(max = 36.dp)
                                            .aspectRatio(1f)
                                            .background(color, CircleShape)
                                            .then(
                                                if (selected) Modifier.border(
                                                    2.dp,
                                                    MaterialTheme.colorScheme.onSurface,
                                                    CircleShape
                                                ) else Modifier
                                            ),
                                        contentAlignment = Alignment.Center,
                                    ) {
                                        if (selected) Icon(
                                            Icons.Rounded.Check,
                                            null,
                                            tint = onColorFor(color),
                                            modifier = Modifier.size(18.dp)
                                        )
                                    }
                                }
                                if (option == Accent.SYSTEM) {
                                    Spacer(
                                        Modifier
                                            .padding(horizontal = dividerPadding)
                                            .size(width = dividerThickness, height = 28.dp)
                                            .background(MaterialTheme.colorScheme.onSurfaceVariant),
                                    )
                                }
                            }
                        }
                        ToggleRow(
                            "Pure black in dark mode",
                            "Deeper blacks on OLED screens",
                            oled,
                            vm::setOledBlack
                        )
                    }
                }
            }

            item { SectionLabel("Storage", Modifier.padding(0.dp)) }
            item {
                val downloads by vm.downloadStates.collectAsStateWithLifecycle()
                val done = downloads.values.filter { it.isDone }
                GrimCard(Modifier.fillMaxWidth()) {
                    Column {
                        Item(
                            "Downloads",
                            if (done.isEmpty()) "Nothing on this device yet"
                            else "${done.size} book${if (done.size == 1) "" else "s"} · ${
                                formatBytes(
                                    done.sumOf { it.bytes })
                            }",
                            onOpenDownloads,
                        )
                        HorizontalDivider()
                        Column(Modifier.padding(horizontal = 16.dp, vertical = 4.dp)) {
                            ToggleRow(
                                "Show Downloads in navigation bar",
                                "Add a Downloads tab to the bottom bar",
                                showDownloadsTab,
                                vm::setShowDownloadsTab,
                            )
                        }
                    }
                }
            }

            item { SectionLabel("Reading", Modifier.padding(0.dp)) }
            item {
                GrimCard(Modifier.fillMaxWidth()) {
                    Column(Modifier.padding(horizontal = 16.dp, vertical = 4.dp)) {
                        ToggleRow(
                            "Volume keys turn pages",
                            "In the readers, the volume buttons turn pages instead of changing the volume",
                            volumeKeyPaging, vm::setVolumeKeyPaging,
                        )
                        if (volumeKeyPaging) {
                            HorizontalDivider()
                            ToggleRow(
                                "Reverse volume keys",
                                "Volume up turns forward and volume down turns back",
                                volumeKeyReverse, vm::setVolumeKeyReverse,
                            )
                        }
                        HorizontalDivider()
                        ToggleRow(
                            "Keep screen on while reading",
                            "The display won't dim or lock while a book is open in the readers",
                            keepScreenOn, vm::setKeepScreenOn,
                        )
                    }
                }
            }

            item { SectionLabel("Home", Modifier.padding(0.dp)) }
            item {
                GrimCard(Modifier.fillMaxWidth()) {
                    Column(Modifier.padding(horizontal = 16.dp, vertical = 4.dp)) {
                        ToggleRow(
                            "Up next in series",
                            "The next unread book of each series you have finished a book in",
                            homeUpNext, vm::setHomeUpNext,
                        )
                        HorizontalDivider()
                        ToggleRow(
                            "Recently finished",
                            "Books marked finished, newest first",
                            homeRecentlyFinished, vm::setHomeRecentlyFinished,
                        )
                    }
                }
            }

            item { SectionLabel("Listening", Modifier.padding(0.dp)) }
            item {
                GrimCard(Modifier.fillMaxWidth()) {
                    Column(Modifier.padding(horizontal = 16.dp, vertical = 4.dp)) {
                        ToggleRow(
                            "Auto-rewind after a pause",
                            "Back up a few seconds on resume, more after a long pause",
                            autoRewind, vm::setAutoRewind,
                        )
                        HorizontalDivider()
                        ToggleRow(
                            "Shake to reset the sleep timer",
                            "A firm shake restarts a running timer at the same length",
                            shakeToReset, vm::setShakeToReset,
                        )
                    }
                }
            }

            item { SectionLabel("About", Modifier.padding(0.dp)) }
            item {
                val latest by vm.latestRelease.collectAsStateWithLifecycle()
                val updateState by vm.updateState.collectAsStateWithLifecycle()
                GrimCard(Modifier.fillMaxWidth()) {
                    Column {
                        // One row: tap it for the release notes; the button on the right is the action.
                        val u = updateState
                        ListItem(
                            modifier = Modifier.clickable { whatsNew = true },
                            headlineContent = { Text("Version ${BuildConfig.VERSION_NAME} (${BuildConfig.VERSION_CODE})") },
                            trailingContent = {
                                when (u) {
                                    is UpdateState.Available -> Button(onClick = {
                                        vm.installUpdate(
                                            u.release
                                        )
                                    }) { Text("Update") }

                                    is UpdateState.Downloading, UpdateState.Checking -> Unit
                                    is UpdateState.Failed -> TextButton(onClick = vm::checkForUpdates) {
                                        Text(
                                            "Retry"
                                        )
                                    }

                                    else -> TextButton(onClick = vm::checkForUpdates) { Text("Check") }
                                }
                            },
                            supportingContent = {
                                Text(
                                    when {
                                        u is UpdateState.Available -> "${u.release.version} is available · what's new"
                                        u is UpdateState.Downloading -> "Downloading ${u.release.version}… ${(u.fraction * 100).toInt()}%"
                                        u is UpdateState.Failed -> "Update failed: ${u.message}"
                                        u is UpdateState.Checking -> "Checking for updates…"
                                        latest != null -> "Up to date · what's new"
                                        else -> "What's new · tap Check to look for updates"
                                    },
                                    color = if (u is UpdateState.Available) MaterialTheme.colorScheme.primary else Color.Unspecified,
                                )
                            },
                            colors = ListItemDefaults.colors(containerColor = Color.Transparent),
                        )
                        if (u is UpdateState.Downloading) {
                            LinearProgressIndicator(
                                progress = { u.fraction },
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(horizontal = 16.dp, vertical = 4.dp)
                                    .height(4.dp),
                                drawStopIndicator = {},
                            )
                        }
                        HorizontalDivider()
                        ListItem(
                            modifier = Modifier.clickable {
                                openInBrowser(
                                    context,
                                    Uri.parse("https://github.com/${UpdateRepository.REPO}")
                                )
                            },
                            leadingContent = { ReaperArt(40.dp) },
                            headlineContent = { Text("GrimReader") },
                            supportingContent = { Text("GPL-3.0-only · github.com/${UpdateRepository.REPO}") },
                            colors = ListItemDefaults.colors(containerColor = Color.Transparent),
                        )
                        HorizontalDivider()
                        Item(
                            "Report an issue",
                            "Open a bug report or feature request on GitHub",
                        ) { openInBrowser(context, newIssueUrl()) }
                        HorizontalDivider()
                        Item("Sign out", "Keep the server, return to sign-in") {
                            confirm = "signout"
                        }
                        HorizontalDivider()
                        Item(
                            "Change server",
                            "Sign out and connect to a different server"
                        ) { confirm = "server" }
                    }
                }
            }
        }

        if (whatsNew) {
            val latest by vm.latestRelease.collectAsStateWithLifecycle()
            ModalBottomSheet(onDismissRequest = { whatsNew = false }) {
                Column(
                    Modifier
                        .padding(horizontal = 24.dp)
                        .padding(bottom = 32.dp)
                ) {
                    Text(latest?.let { "Version ${it.version}" } ?: "What's new",
                        style = MaterialTheme.typography.titleLarge)
                    Spacer(Modifier.height(8.dp))
                    val notes = latest?.notes?.takeIf { it.isNotBlank() }
                    if (notes != null) {
                        Text(
                            releaseNotesText(
                                notes,
                                MaterialTheme.colorScheme.primary
                            ) { openInBrowser(context, it) },
                            style = MaterialTheme.typography.bodyMedium,
                        )
                    } else {
                        Text(
                            if (latest == null) "Release notes could not be loaded. Check your connection and try again."
                            else "No notes for this release.",
                            style = MaterialTheme.typography.bodyMedium,
                        )
                    }
                }
            }
        }
    }

    confirm?.let { which ->
        AlertDialog(
            onDismissRequest = { confirm = null },
            title = { Text(if (which == "signout") "Sign out?" else "Change server?") },
            text = {
                Text(
                    if (which == "signout") "You will need to sign in again to read or listen."
                    else "This signs you out and asks for a server address again.",
                )
            },
            confirmButton = {
                TextButton(onClick = {
                    if (which == "signout") vm.signOut() else vm.changeServer()
                    confirm = null
                }) { Text(if (which == "signout") "Sign out" else "Change server") }
            },
            dismissButton = { TextButton(onClick = { confirm = null }) { Text("Cancel") } },
        )
    }
}

private val releaseLink = Regex("""https://[^\s)]+""")

/**
 * GitHub's generated release notes as text: the markdown bullets and bold marks
 * tidied, and every https link tappable (a pull request reads as "#222", a
 * compare link as its tag range) in a Custom Tab.
 */
private fun releaseNotesText(
    notes: String,
    linkColor: Color,
    open: (Uri) -> Unit
): AnnotatedString = buildAnnotatedString {
    val style =
        TextLinkStyles(SpanStyle(color = linkColor, textDecoration = TextDecoration.Underline))
    notes.trim().lines()
        .joinToString("\n") { it.removePrefix("## ").replaceFirst("* ", "• ").replace("**", "") }
        .let { text ->
            var last = 0
            for (m in releaseLink.findAll(text)) {
                append(text.substring(last, m.range.first))
                val url = m.value
                val label = Regex("""/pull/(\d+)$""").find(url)?.let { "#${it.groupValues[1]}" }
                    ?: url.substringAfter("/compare/", "").takeIf { it.isNotEmpty() && "/" !in it }
                    ?: url
                withLink(LinkAnnotation.Url(url, style) { open(Uri.parse(url)) }) { append(label) }
                last = m.range.last + 1
            }
            append(text.substring(last))
        }
}

/** Opens [url] in a Custom Tab, the same way OidcFlow opens the sign-in page. */
private fun openInBrowser(context: Context, url: Uri) {
    val tab = CustomTabsIntent.Builder().setShowTitle(true).build()
    tab.intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
    tab.launchUrl(context, url)
}

/** A new-issue link pre-filled with the installed version and device, so a report doesn't start blank. */
private fun newIssueUrl(): Uri {
    val body = """
        **App version:** ${BuildConfig.VERSION_NAME} (${BuildConfig.VERSION_CODE})
        **Android version:** ${Build.VERSION.RELEASE} (API ${Build.VERSION.SDK_INT})
        **Device:** ${Build.MANUFACTURER} ${Build.MODEL}

        <!-- What happened? What did you expect instead? -->
    """.trimIndent()
    return Uri.parse("https://github.com/${UpdateRepository.REPO}/issues/new").buildUpon()
        .appendQueryParameter("body", body)
        .build()
}

@Composable
private fun Item(title: String, subtitle: String, onClick: (() -> Unit)? = null) {
    ListItem(
        modifier = if (onClick != null) Modifier.clickable(onClick = onClick) else Modifier,
        headlineContent = { Text(title) },
        supportingContent = { Text(subtitle) },
        colors = ListItemDefaults.colors(containerColor = Color.Transparent),
    )
}

@Composable
private fun ToggleRow(
    title: String,
    subtitle: String,
    value: Boolean,
    onChange: (Boolean) -> Unit
) {
    // The row is the control (one merged TalkBack node, whole row tappable); the switch is decorative.
    Row(
        Modifier
            .fillMaxWidth()
            .toggleable(value = value, role = Role.Switch, onValueChange = onChange)
            .padding(vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f)) {
            Text(title, style = MaterialTheme.typography.bodyLarge)
            Text(
                subtitle,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
        Switch(checked = value, onCheckedChange = null)
    }
}
