package com.linkedplayer.app.ui

import android.Manifest
import android.content.pm.PackageManager
import android.os.Build
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.BarChart
import androidx.compose.material.icons.filled.Dns
import androidx.compose.material.icons.filled.LibraryMusic
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.ContextCompat
import androidx.media3.common.Player
import androidx.media3.session.MediaController
import com.linkedplayer.app.CrashLog
import com.linkedplayer.app.state.AppViewModel
import com.linkedplayer.app.ui.library.DownloadQualityDialog
import com.linkedplayer.app.ui.library.LibraryTab
import com.linkedplayer.app.ui.parts.BAR_FADE
import com.linkedplayer.app.ui.parts.BAR_GAP
import com.linkedplayer.app.ui.parts.BottomFade
import com.linkedplayer.app.ui.parts.CenterMessage
import com.linkedplayer.app.ui.parts.GlassAccent
import com.linkedplayer.app.ui.parts.LocalBars
import com.linkedplayer.app.ui.parts.LocalCovered
import com.linkedplayer.app.ui.parts.LocalFavorites
import com.linkedplayer.app.ui.parts.LocalFlagMissing
import com.linkedplayer.app.ui.parts.LocalGlass
import com.linkedplayer.app.ui.parts.LocalNowPlaying
import com.linkedplayer.app.ui.parts.RedTextButton
import com.linkedplayer.app.ui.parts.glass
import com.linkedplayer.app.ui.parts.glassLook
import com.linkedplayer.app.ui.parts.groupTagsFor
import com.linkedplayer.app.ui.parts.keepTaps
import com.linkedplayer.app.ui.parts.opaque
import com.linkedplayer.app.ui.parts.rememberTick
import com.linkedplayer.app.ui.parts.tabBarHeight
import com.linkedplayer.app.ui.playing.FollowPlayer
import com.linkedplayer.app.ui.playing.MiniPlayer
import com.linkedplayer.app.ui.playing.NowPlayingScreen
import com.linkedplayer.app.ui.playing.WatchBar
import com.linkedplayer.app.ui.playing.WatchRemoteSheet
import com.linkedplayer.app.ui.settings.ServerTab
import com.linkedplayer.app.ui.settings.SettingsTab
import com.linkedplayer.app.ui.stats.StatsTab
import com.linkedplayer.app.watch.WatchRemote
import dev.chrisbanes.haze.hazeSource
import dev.chrisbanes.haze.rememberHazeState

/** The bottom tabs. Search isn't a page of its own: it opens Search in the Library tab. */
private enum class Tab(val label: String, val icon: ImageVector) {
    Library("Library", Icons.Filled.LibraryMusic), Stats("Stats", Icons.Filled.BarChart),
    Server("Server", Icons.Filled.Dns), Settings("Settings", Icons.Filled.Settings), Search("Search", Icons.Filled.Search)
}

/** The whole app: the tabs' pages, the floating bars over them, and Now Playing over everything. */
@Composable
fun App(vm: AppViewModel, controller: MediaController?) {
    val ctx = LocalContext.current
    val permission = rememberMusicPermission()
    LaunchedEffect(permission.granted) { if (permission.granted) vm.loadSongs() else permission.ask() }
    // Pick up changes on the music server (new albums etc.) in the background.
    LaunchedEffect(Unit) { vm.server.sync(quiet = true) }
    // Is the watch playing something? (It also tells us whenever that changes.)
    LaunchedEffect(Unit) { WatchRemote.refresh(ctx) }

    val player = vm.player
    FollowPlayer(player, controller)
    var tab by rememberSaveable { mutableStateOf(Tab.Library) }
    var showNowPlaying by rememberSaveable { mutableStateOf(false) }
    if (player.nothingQueued) showNowPlaying = false
    fun openInLibrary(route: String) {
        vm.openInLibrary(route)
        tab = Tab.Library
        showNowPlaying = false
    }

    CrashDialog()
    vm.downloads.request?.let { DownloadQualityDialog(vm, it) }
    CompositionLocalProvider(LocalNowPlaying provides player, LocalFavorites provides vm.lists.favoriteIds, LocalFlagMissing provides vm.settings.flagMissingInfo) {
        Box(Modifier.fillMaxSize()) {
            // While Now Playing covers it, screen readers don't see the page underneath either.
            Box(if (showNowPlaying) Modifier.clearAndSetSemantics { } else Modifier) {
                CompositionLocalProvider(LocalCovered provides showNowPlaying) {
                    Shell(vm, controller, permission, tab, { tab = it }, ::openInLibrary) { showNowPlaying = true }
                }
            }
            AnimatedVisibility(
                visible = showNowPlaying,
                enter = slideInVertically(tween(350)) { it },
                exit = slideOutVertically(tween(300)) { it },
            ) { NowPlayingScreen(player, controller, vm, ::openInLibrary) { showNowPlaying = false } }
        }
    }
}

/** The page of the chosen [tab], filling the screen and scrolling behind the floating bars. */
@Composable
private fun Shell(
    vm: AppViewModel, controller: MediaController?, permission: MusicPermission,
    tab: Tab, onTab: (Tab) -> Unit, openInLibrary: (String) -> Unit, openNowPlaying: () -> Unit,
) {
    // How often each tab was tapped while it was already open: that goes back to its first page.
    val reselect = remember { mutableStateMapOf<Tab, Int>() }
    val glass = rememberHazeState()
    var showWatch by remember { mutableStateOf(false) }
    Scaffold(
        containerColor = MaterialTheme.colorScheme.background,
        snackbarHost = { Messages(vm) },
        bottomBar = {
            // Floating glass: the watch's bar, the mini player and the tabs, over the page behind.
            CompositionLocalProvider(LocalGlass provides glass) {
                Column(
                    Modifier.keepTaps().fillMaxWidth().navigationBarsPadding().padding(start = 14.dp, end = 14.dp, top = BAR_GAP, bottom = BAR_GAP),
                    verticalArrangement = Arrangement.spacedBy(BAR_GAP)
                ) {
                    // The watch playing its own music: shown above the phone's mini player.
                    WatchBar { showWatch = true }
                    MiniPlayer(vm.player, controller, openNowPlaying)
                    TabBar(tab, onTab = { t -> if (tab == t) reselect[t] = (reselect[t] ?: 0) + 1 else onTab(t) }, onSearch = { openInLibrary("search") })
                }
            }
        }
    ) { padding ->
        Box(Modifier.fillMaxSize().hazeSource(glass)) {
            // LocalBars says how much of the page the bars cover.
            val covered = PaddingValues(top = padding.calculateTopPadding(), bottom = padding.calculateBottomPadding() + BAR_FADE - BAR_GAP)
            // Landscape: clear of the navigation buttons or camera cutout at the sides.
            val sides = LocalLayoutDirection.current
            CompositionLocalProvider(LocalBars provides covered) {
                Box(Modifier.fillMaxSize().padding(start = padding.calculateStartPadding(sides), end = padding.calculateEndPadding(sides))) {
                    if (!permission.granted && tab == Tab.Library) {
                        CenterMessage("Linked Player needs access to the music on your phone.", action = "Allow access", onAction = permission.ask)
                    } else TabPages(tab) { t ->
                        val again = reselect[t] ?: 0
                        when (t) {
                            Tab.Library -> LibraryTab(vm, controller, remember(vm.lists.groups, vm.groupArt.colors, vm.settings.artColors) { groupTagsFor(vm, null) }, again)
                            Tab.Stats -> StatsTab(vm, controller, again, openInLibrary)
                            Tab.Server -> ServerTab(vm, again)
                            Tab.Settings -> SettingsTab(vm, again)
                            Tab.Search -> {}
                        }
                    }
                }
            }
            BottomFade(
                barsHeight = padding.calculateBottomPadding(),
                tabsHeight = tabBarHeight + BAR_GAP * 2 + WindowInsets.navigationBars.asPaddingValues().calculateBottomPadding(),
            )
        }
    }
    if (showWatch) WatchRemoteSheet(vm) { showWatch = false }
}

/** Tabs fade into each other, with a slight lift. Each keeps its place (open page, scroll) while you visit the others. */
@Composable
private fun TabPages(tab: Tab, page: @Composable (Tab) -> Unit) {
    val kept = rememberSaveableStateHolder()
    AnimatedContent(
        targetState = tab,
        transitionSpec = {
            (fadeIn(tween(220, delayMillis = 60)) + scaleIn(tween(220, delayMillis = 60), initialScale = 0.98f)) togetherWith fadeOut(tween(120))
        },
        label = "tabs"
    ) { t -> kept.SaveableStateProvider(t.name) { page(t) } }
}

/** The app's short messages ("Added to queue"), some with Undo. */
@Composable
private fun Messages(vm: AppViewModel) {
    val host = remember { SnackbarHostState() }
    LaunchedEffect(vm.snack) {
        val snack = vm.snack ?: return@LaunchedEffect
        val result = host.showSnackbar(snack.message, snack.actionLabel, duration = SnackbarDuration.Short)
        if (result == SnackbarResult.ActionPerformed) snack.action?.invoke()
        vm.clearSnack(snack)
    }
    SnackbarHost(host) { data ->
        Snackbar(data, Modifier.padding(horizontal = 4.dp), shape = RoundedCornerShape(14.dp), actionColor = MaterialTheme.colorScheme.inversePrimary)
    }
}

/** Whether the app may read the phone's music, and asking for it (and, on newer phones, for notifications). */
private class MusicPermission(val granted: Boolean, val ask: () -> Unit)

@Composable
private fun rememberMusicPermission(): MusicPermission {
    val ctx = LocalContext.current
    val music = if (Build.VERSION.SDK_INT >= 33) Manifest.permission.READ_MEDIA_AUDIO else Manifest.permission.READ_EXTERNAL_STORAGE
    var granted by remember { mutableStateOf(ContextCompat.checkSelfPermission(ctx, music) == PackageManager.PERMISSION_GRANTED) }
    val launcher = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { granted = it[music] == true }
    return MusicPermission(granted) {
        launcher.launch(if (Build.VERSION.SDK_INT >= 33) arrayOf(music, Manifest.permission.POST_NOTIFICATIONS) else arrayOf(music))
    }
}

/** After a crash: its details, to copy and send along. */
@Composable
private fun CrashDialog() {
    val ctx = LocalContext.current
    var report by remember { mutableStateOf(CrashLog.take(ctx)) }
    val clipboard = LocalClipboardManager.current
    report?.let { text ->
        AlertDialog(
            onDismissRequest = { report = null },
            title = { Text("The app crashed last time") },
            text = {
                Column {
                    Text("Copy these details and send them along so it can be fixed.", fontSize = 14.sp)
                    Spacer(Modifier.height(8.dp))
                    Text(
                        text, fontSize = 11.sp, lineHeight = 13.sp, fontFamily = FontFamily.Monospace,
                        modifier = Modifier.heightIn(max = 320.dp).verticalScroll(rememberScrollState())
                    )
                }
            },
            confirmButton = { TextButton(onClick = { clipboard.setText(AnnotatedString(text)); report = null }) { Text("Copy details") } },
            dismissButton = { RedTextButton("Close") { report = null } }
        )
    }
}

/** The tabs in a floating glass capsule, with a highlight that slides to the chosen one, and Search beside it. */
@Composable
private fun TabBar(current: Tab, onTab: (Tab) -> Unit, onSearch: () -> Unit) {
    val tick = rememberTick()
    val tabs = Tab.entries - Tab.Search
    val look = glassLook
    val tall = tabBarHeight
    // Grows with the phone's font size, as far as four tabs fit beside Search.
    val label = with(LocalDensity.current) { minOf(11.sp.toDp(), 14.dp).toSp() }
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
        BoxWithConstraints(Modifier.weight(1f).height(tall).glass(CircleShape).padding(6.dp)) {
            val each = maxWidth / tabs.size
            val at by animateDpAsState(
                each * tabs.indexOf(current).coerceAtLeast(0),
                spring(dampingRatio = 0.75f, stiffness = 500f), label = "tabHighlight"
            )
            Box(Modifier.offset { IntOffset(at.roundToPx(), 0) }.width(each).fillMaxHeight().clip(CircleShape).background(opaque(look.pill).copy(alpha = look.pillAlpha)))
            Row(Modifier.fillMaxSize().selectableGroup()) {
                tabs.forEach { t ->
                    val chosen = t == current
                    val color by animateColorAsState(if (chosen) GlassAccent else opaque(look.secondary), tween(180), label = "tabColor")
                    Column(
                        Modifier.weight(1f).fillMaxHeight().clip(CircleShape).selectable(
                            selected = chosen, role = Role.Tab,
                            interactionSource = remember { MutableInteractionSource() }, indication = null, // the sliding highlight shows the tap
                        ) {
                            tick()
                            onTab(t)
                        },
                        verticalArrangement = Arrangement.Center,
                        horizontalAlignment = Alignment.CenterHorizontally,
                    ) {
                        Icon(t.icon, contentDescription = null, tint = color, modifier = Modifier.size(24.dp))
                        Text(t.label, fontSize = label, lineHeight = label * 1.3f, fontWeight = FontWeight.SemiBold, color = color, maxLines = 1)
                    }
                }
            }
        }
        Box(
            Modifier.size(tall).glass(CircleShape).clickable(role = Role.Button) {
                tick()
                onSearch()
            },
            contentAlignment = Alignment.Center
        ) {
            Icon(Icons.Filled.Search, contentDescription = "Search", tint = MaterialTheme.colorScheme.onBackground, modifier = Modifier.size(27.dp))
        }
    }
}
