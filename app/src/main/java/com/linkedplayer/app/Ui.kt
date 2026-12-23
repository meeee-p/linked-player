package com.linkedplayer.app

import com.linkedplayer.shared.songCount
import android.Manifest
import android.app.Activity
import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import android.util.LruCache
import android.util.Size
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.draggable
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.material.icons.automirrored.filled.PlaylistPlay
import androidx.compose.material.icons.automirrored.filled.QueueMusic
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.ui.semantics.Role
import dev.chrisbanes.haze.hazeSource
import dev.chrisbanes.haze.rememberHazeState
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.*
import androidx.compose.material.icons.filled.*
import androidx.compose.material.icons.outlined.Cloud
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.animation.Crossfade
import androidx.compose.ui.platform.LocalView
import androidx.core.view.WindowCompat
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.togetherWith
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.ContextCompat
import androidx.media3.common.Player
import androidx.media3.session.MediaController
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.util.Collections

// ---------------- Theme ----------------

/** Accent colors to pick from in Settings → Appearance. Red is Apple Music's; Purple is the app icon's. */
enum class AccentChoice(val label: String, private val argb: Long) {
    Red("Red", 0xFFFA2D48),
    Pink("Pink", 0xFFFF375F),
    Orange("Orange", 0xFFFF9F0A),
    Green("Green", 0xFF30D158),
    Teal("Teal", 0xFF30B0C7),
    Blue("Blue", 0xFF0A84FF),
    Indigo("Indigo", 0xFF5E5CE6),
    Purple("Purple (app icon)", 0xFFAF52DE);

    val color: Color get() = Color(argb)
}

/** The chosen accent color, used for buttons, links, highlights and the theme's primary color. */
object Accent {
    var choice by mutableStateOf(AccentChoice.Red)
        private set

    /** Call before the first screen is drawn, so it doesn't flash red. */
    fun load(context: Context) {
        choice = saved(context)
    }

    /** The saved choice (also read by the home-screen widget, outside Compose). */
    fun saved(context: Context): AccentChoice {
        val name = context.getSharedPreferences("settings", Context.MODE_PRIVATE).getString("accent", null)
        return AccentChoice.entries.firstOrNull { it.name == name } ?: AccentChoice.Red
    }

    fun set(context: Context, value: AccentChoice) {
        choice = value
        context.getSharedPreferences("settings", Context.MODE_PRIVATE).edit().putString("accent", value.name).apply()
        NowPlayingWidget.refresh(context) // its Shuffle button uses the accent too
    }
}

/** "3:07": a song length or position (minutes:seconds). */
internal fun formatTime(ms: Long): String {
    val total = (ms / 1000).coerceAtLeast(0)
    return "%d:%02d".format(total / 60, total % 60)
}

/** The accent color (reading it in a screen redraws that screen when the color changes). */
internal val AccentColor: Color get() = Accent.choice.color

/** Colors for the side bar on linked songs; each group gets one. */
internal val GroupColors = listOf(
    Color(0xFFFF9F0A), // orange
    Color(0xFF30B0C7), // teal
    Color(0xFFAF52DE), // purple
    Color(0xFF34C759), // green
    Color(0xFF0A84FF), // blue
    Color(0xFFFFD60A), // yellow
)

/** Which group a song belongs to, and that group's color. */
data class GroupTag(val groupId: String, val color: Color)

/**
 * The colored bar on the left of a linked song. When the songs above/below are in the same
 * group, the bar runs to the row edge so neighbouring bars join into one continuous line.
 */
@Composable
internal fun GroupBar(color: Color?, joinTop: Boolean, joinBottom: Boolean, inset: Dp = 10.dp) {
    // On a page in its cover's colors, a bar in one of those same colors still has to stand out.
    val cover = LocalCover.current
    val shown = remember(color, cover) { if (color == null || cover == null) color else opaque(cover.bar(color.rgb())) }
    Box(
        Modifier.width(4.dp).fillMaxHeight()
            .padding(top = if (joinTop) 0.dp else inset, bottom = if (joinBottom) 0.dp else inset)
            .clip(
                RoundedCornerShape(
                    topEnd = if (joinTop) 0.dp else 2.dp,
                    bottomEnd = if (joinBottom) 0.dp else 2.dp
                )
            )
            .background(shown ?: Color.Transparent)
    )
}

/** A group's bar color: its custom color, else from its album art, else a color from [GroupColors]. */
internal fun groupColor(vm: AppViewModel, index: Int, group: LinkGroup): Color =
    group.color?.let { Color(it) }
        ?: (if (vm.artColorsEnabled) vm.groupArtColors[group.id]?.let { Color(it) } else null)
        ?: GroupColors[index % GroupColors.size]

/** Song id -> its group's tag. In a [playlist], the playlist's own links win over library-wide ones. */
internal fun groupTagsFor(vm: AppViewModel, playlist: Playlist?): Map<Long, GroupTag> {
    val map = HashMap<Long, GroupTag>()
    vm.groups.forEachIndexed { i, g ->
        val tag = GroupTag(g.id, groupColor(vm, i, g))
        g.songIds.forEach { map[it] = tag }
    }
    playlist?.groups?.forEachIndexed { i, g ->
        val tag = GroupTag(g.id, groupColor(vm, vm.groups.size + i, g))
        g.songIds.forEach { map[it] = tag }
    }
    return map
}

/** For row [index] in [ids], whether the bar should join the rows above and below. */
internal fun joins(ids: List<Long>, index: Int, tags: Map<Long, GroupTag>): Pair<Boolean, Boolean> {
    val g = tags[ids[index]]?.groupId ?: return false to false
    val up = index > 0 && tags[ids[index - 1]]?.groupId == g
    val down = index < ids.lastIndex && tags[ids[index + 1]]?.groupId == g
    return up to down
}

@Composable
fun AppTheme(themeMode: ThemeMode = ThemeMode.System, content: @Composable () -> Unit) {
    val dark = when (themeMode) {
        ThemeMode.System -> isSystemInDarkTheme()
        ThemeMode.Light -> false
        ThemeMode.Dark -> true
    }
    val view = LocalView.current
    SideEffect {
        val window = (view.context as? Activity)?.window ?: return@SideEffect
        WindowCompat.getInsetsController(window, view).apply {
            isAppearanceLightStatusBars = !dark
            isAppearanceLightNavigationBars = !dark
        }
    }
    // The accent as text and icons: moved a little lighter (dark theme) or darker (light theme) when
    // it's too faint to read on the cards, like Apple's own "increased contrast" colors.
    val accent = AccentColor
    val primary = remember(accent, dark) { opaque(GlassColors.legible(accent.rgb(), if (dark) 0x1C1C1E else 0xF2F2F7)) }
    val scheme = if (dark) {
        darkColorScheme(
            primary = primary, onPrimary = Color.White,
            background = Color.Black, onBackground = Color.White,
            surface = Color.Black, onSurface = Color.White,
            surfaceVariant = Color(0xFF1C1C1E), onSurfaceVariant = Color(0xFF8E8E93),
            // Chosen segments and pop-up messages in gray (Android's defaults are purple).
            secondaryContainer = Color(0xFF48484A), onSecondaryContainer = Color.White,
            inverseSurface = Color(0xFFE5E5EA), inverseOnSurface = Color.Black,
            inversePrimary = remember(accent) { opaque(GlassColors.legible(accent.rgb(), 0xE5E5EA)) }, // "Undo" on a message
            surfaceContainerLowest = Color.Black, surfaceContainerLow = Color(0xFF0E0E0F),
            surfaceContainer = Color(0xFF161618), surfaceContainerHigh = Color(0xFF1C1C1E),
            surfaceContainerHighest = Color(0xFF2C2C2E),
            outlineVariant = Color(0xFF38383A),
        )
    } else {
        lightColorScheme(
            primary = primary, onPrimary = Color.White,
            background = Color.White, onBackground = Color.Black,
            surface = Color.White, onSurface = Color.Black,
            surfaceVariant = Color(0xFFF2F2F7), onSurfaceVariant = Color(0xFF8E8E93),
            secondaryContainer = Color(0xFFE5E5EA), onSecondaryContainer = Color.Black,
            inverseSurface = Color(0xFF2C2C2E), inverseOnSurface = Color.White,
            inversePrimary = remember(accent) { opaque(GlassColors.legible(accent.rgb(), 0x2C2C2E)) },
            surfaceContainerLowest = Color.White, surfaceContainerLow = Color(0xFFFAFAFA),
            surfaceContainer = Color(0xFFF7F7F7), surfaceContainerHigh = Color.White,
            surfaceContainerHighest = Color(0xFFF2F2F7),
            outlineVariant = Color(0xFFE5E5EA),
        )
    }
    CompositionLocalProvider(LocalBlurOn provides rememberBlurOn()) {
        MaterialTheme(colorScheme = scheme, content = content)
    }
}

internal val Secondary @Composable get() = MaterialTheme.colorScheme.onSurfaceVariant

@Composable
internal fun LargeTitle(text: String, horizontal: Dp = 20.dp) {
    Text(
        text,
        modifier = Modifier.padding(start = horizontal, end = horizontal, top = 16.dp, bottom = 8.dp),
        style = TextStyle(fontSize = 34.sp, fontWeight = FontWeight.Bold, color = MaterialTheme.colorScheme.onBackground)
    )
}

/**
 * The Play / Shuffle pair at the top of a list: the main one ([solid]) in the accent color (or in
 * [fill], with [onFill] text), the others clear glass.
 */
@Composable
internal fun PillButton(
    text: String, icon: ImageVector, modifier: Modifier = Modifier, enabled: Boolean = true, solid: Boolean = false,
    fill: Color = AccentFill, onFill: Color = Color.White, onClick: () -> Unit,
) {
    val interaction = remember { MutableInteractionSource() }
    val haptic = LocalHapticFeedback.current
    Button(
        onClick = { haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove); onClick() },
        enabled = enabled,
        interactionSource = interaction,
        modifier = modifier.height(48.dp).pressScale(interaction).then(if (solid) Modifier else Modifier.clearGlass(CircleShape)),
        shape = CircleShape,
        colors = ButtonDefaults.buttonColors(
            containerColor = if (solid) fill else Color.Transparent,
            contentColor = if (solid) onFill else MaterialTheme.colorScheme.onBackground,
            disabledContainerColor = if (solid) MaterialTheme.colorScheme.surfaceVariant else Color.Transparent,
        ),
        elevation = null
    ) {
        Icon(icon, contentDescription = null, modifier = Modifier.size(20.dp))
        Spacer(Modifier.width(6.dp))
        Text(text, fontWeight = FontWeight.SemiBold, fontSize = 16.sp)
    }
}

@Composable
internal fun RedTextButton(text: String, enabled: Boolean = true, fontSize: Int = 16, onClick: () -> Unit) {
    TextButton(onClick = onClick, enabled = enabled) {
        Text(text, color = if (enabled) MaterialTheme.colorScheme.primary else Secondary, fontSize = fontSize.sp)
    }
}

// ---------------- Album art ----------------

internal object ArtCache {
    /** Bumped when album art is changed, so every cover reloads. */
    var version by mutableIntStateOf(0)

    fun clear() {
        images.evictAll()
        missing.clear()
        version++
    }

    val images = LruCache<Long, ImageBitmap>(300)
    val missing: MutableSet<Long> = Collections.synchronizedSet(HashSet())
}

@Composable
internal fun Artwork(songId: Long?, size: Dp, corner: Dp = 6.dp) {
    val ctx = LocalContext.current
    val art by produceState<ImageBitmap?>(initialValue = songId?.let { ArtCache.images.get(it) }, songId, ArtCache.version) {
        // Start from this song's cached art (or none), never the previous song's.
        value = songId?.let { ArtCache.images.get(it) }
        if (songId == null || value != null || songId in ArtCache.missing) {
            return@produceState
        }
        value = withContext(Dispatchers.IO) {
            try {
                ArtLoader.load(ctx, songId, 300)?.asImageBitmap()
            } catch (e: Exception) {
                null
            }
        }
        val loaded = value
        if (loaded != null) ArtCache.images.put(songId, loaded) else ArtCache.missing.add(songId)
    }

    Box(
        Modifier.size(size).clip(RoundedCornerShape(corner)).background(MaterialTheme.colorScheme.surfaceContainerHighest),
        contentAlignment = Alignment.Center
    ) {
        Crossfade(targetState = art, animationSpec = tween(250), label = "art") { bmp ->
            Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                if (bmp != null) {
                    Image(bmp, contentDescription = null, modifier = Modifier.fillMaxSize(), contentScale = ContentScale.Crop)
                } else {
                    Icon(Icons.Filled.MusicNote, contentDescription = null, tint = Secondary, modifier = Modifier.size(size * 0.45f))
                }
            }
        }
    }
}

// ---------------- App shell ----------------

/** The bottom tabs. Search isn't a page of its own: it opens Search in the Library tab. */
private enum class Tab(val label: String) { Library("Library"), Stats("Stats"), Server("Server"), Settings("Settings"), Search("Search") }

@Composable
fun App(vm: AppViewModel, controller: MediaController?) {
    val ctx = LocalContext.current
    var crash by remember { mutableStateOf(CrashLog.take(ctx)) }
    vm.downloadRequest?.let { DownloadQualityDialog(vm, it) }
    crash?.let { report ->
        val clipboard = androidx.compose.ui.platform.LocalClipboardManager.current
        AlertDialog(
            onDismissRequest = { crash = null },
            title = { Text("The app crashed last time") },
            text = {
                Column {
                    Text("Copy these details and send them along so it can be fixed.", fontSize = 14.sp)
                    Spacer(Modifier.height(8.dp))
                    Text(
                        report, fontSize = 11.sp, lineHeight = 13.sp,
                        fontFamily = androidx.compose.ui.text.font.FontFamily.Monospace,
                        modifier = Modifier.heightIn(max = 320.dp).verticalScroll(androidx.compose.foundation.rememberScrollState())
                    )
                }
            },
            confirmButton = {
                TextButton(onClick = {
                    clipboard.setText(androidx.compose.ui.text.AnnotatedString(report))
                    crash = null
                }) { Text("Copy details") }
            },
            dismissButton = { RedTextButton("Close") { crash = null } }
        )
    }
    val audioPermission =
        if (Build.VERSION.SDK_INT >= 33) Manifest.permission.READ_MEDIA_AUDIO
        else Manifest.permission.READ_EXTERNAL_STORAGE

    var granted by remember {
        mutableStateOf(ContextCompat.checkSelfPermission(ctx, audioPermission) == PackageManager.PERMISSION_GRANTED)
    }
    val launcher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions()
    ) { result -> granted = result[audioPermission] == true }

    fun requestPermissions() {
        val perms = mutableListOf(audioPermission)
        if (Build.VERSION.SDK_INT >= 33) perms.add(Manifest.permission.POST_NOTIFICATIONS)
        launcher.launch(perms.toTypedArray())
    }

    LaunchedEffect(granted) {
        if (granted) vm.loadSongs() else requestPermissions()
    }
    // Pick up changes on the music server (new albums etc.) in the background.
    LaunchedEffect(Unit) { vm.server.sync(quiet = true) }

    var tab by rememberSaveable { mutableStateOf(Tab.Library) }

    val tabStates = androidx.compose.runtime.saveable.rememberSaveableStateHolder()

    val reselect = remember { androidx.compose.runtime.mutableStateMapOf<Tab, Int>() }

    // Song id -> its group's color, shared by every screen.
    val groupColors = remember(vm.groups, vm.groupArtColors, vm.artColorsEnabled) { groupTagsFor(vm, null) }

    val player = rememberPlayerUi(controller)
    var showNowPlaying by rememberSaveable { mutableStateOf(false) }
    var showWatchSheet by remember { mutableStateOf(false) }
    // Is the watch playing something? (It also tells us whenever that changes.)
    val appContext = LocalContext.current
    LaunchedEffect(Unit) { WatchRemote.refresh(appContext) }
    if (!player.hasSong) showNowPlaying = false

    val snackbarHost = remember { SnackbarHostState() }
    LaunchedEffect(vm.snack) {
        val snack = vm.snack ?: return@LaunchedEffect
        val result = snackbarHost.showSnackbar(snack.message, snack.actionLabel, duration = SnackbarDuration.Short)
        if (result == SnackbarResult.ActionPerformed) snack.action?.invoke()
        vm.clearSnack(snack)
    }

    val queueSwipe = remember(vm, controller) { QueueSwipe(vm, controller) }
    val glass = rememberHazeState()
    CompositionLocalProvider(LocalQueueSwipe provides queueSwipe, LocalNowPlaying provides player, LocalFavorites provides vm.favoriteIds, LocalFlagMissing provides vm.flagMissingInfo) {
    Box(Modifier.fillMaxSize()) {
    Scaffold(
        containerColor = MaterialTheme.colorScheme.background,
        snackbarHost = {
            SnackbarHost(snackbarHost) { data ->
                Snackbar(
                    data,
                    shape = RoundedCornerShape(14.dp),
                    actionColor = MaterialTheme.colorScheme.inversePrimary,
                    modifier = Modifier.padding(horizontal = 4.dp)
                )
            }
        },
        bottomBar = {
            // Floating glass: the watch's bar, the mini player and the tabs, over the page behind.
            CompositionLocalProvider(LocalGlass provides glass) {
                Column(
                    Modifier.keepTaps().fillMaxWidth().navigationBarsPadding().padding(start = 14.dp, end = 14.dp, top = BAR_GAP, bottom = BAR_GAP),
                    verticalArrangement = Arrangement.spacedBy(BAR_GAP)
                ) {
                    // The watch playing its own music: shown above the phone's mini player.
                    WatchBar { showWatchSheet = true }
                    MiniPlayer(player, controller) { showNowPlaying = true }
                    TabBar(
                        tab,
                        // Tapping the tab you're on goes back to its main page.
                        onTab = { t -> if (tab == t) reselect[t] = (reselect[t] ?: 0) + 1 else tab = t },
                        onSearch = { vm.openInLibrary("search"); tab = Tab.Library },
                    )
                }
            }
        }
    ) { padding ->
        // The page fills the screen and scrolls behind the bars; LocalBars says how much they cover.
        Box(Modifier.fillMaxSize().hazeSource(glass)) {
        val covered = PaddingValues(top = padding.calculateTopPadding(), bottom = padding.calculateBottomPadding() + BAR_FADE - BAR_GAP)
        CompositionLocalProvider(LocalBars provides covered) {
        // Landscape: clear of the navigation buttons or camera cutout at the sides.
        val sides = LocalLayoutDirection.current
        Box(Modifier.fillMaxSize().padding(start = padding.calculateStartPadding(sides), end = padding.calculateEndPadding(sides))) {
            if (!granted && tab == Tab.Library) {
                CenterMessage(
                    "Linked Player needs access to the music on your phone.",
                    action = "Allow access",
                    onAction = { requestPermissions() }
                )
            } else {
                // Tabs fade into each other, with a slight lift.
                androidx.compose.animation.AnimatedContent(
                    targetState = tab,
                    transitionSpec = {
                        (fadeIn(tween(220, delayMillis = 60)) + androidx.compose.animation.scaleIn(tween(220, delayMillis = 60), initialScale = 0.98f)) togetherWith
                            fadeOut(tween(120))
                    },
                    label = "tabs"
                ) { t ->
                    // Each tab keeps its place (open page, scroll) while you visit the others.
                    tabStates.SaveableStateProvider(t.name) {
                        val again = reselect[t] ?: 0
                        when (t) {
                            Tab.Library -> LibraryScreen(vm, controller, groupColors, again)
                            Tab.Stats -> StatsScreen(vm, controller, again) { route -> vm.openInLibrary(route); tab = Tab.Library }
                            Tab.Server -> ServerScreen(vm, again)
                            Tab.Settings -> SettingsScreen(vm, again)
                            Tab.Search -> {}
                        }
                    }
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
    if (showWatchSheet) WatchRemoteSheet(vm) { showWatchSheet = false }
    AnimatedVisibility(
        visible = showNowPlaying,
        enter = slideInVertically(tween(350)) { it },
        exit = slideOutVertically(tween(300)) { it },
    ) {
        NowPlayingScreen(
            player, controller, vm,
            onOpenLibrary = { route ->
                vm.openInLibrary(route)
                tab = Tab.Library
                showNowPlaying = false
            },
        ) { showNowPlaying = false }
    }
    }
    }
}

/** The tabs in a floating glass capsule, with a highlight that slides to the chosen one, and Search beside it. */
@Composable
private fun TabBar(current: Tab, onTab: (Tab) -> Unit, onSearch: () -> Unit) {
    val haptic = LocalHapticFeedback.current
    val tabs = Tab.entries - Tab.Search
    val look = glassLook
    val tall = tabBarHeight
    // Grows with the phone's font size, as far as four tabs fit beside Search.
    val label = with(LocalDensity.current) { minOf(11.sp.toDp(), 14.dp).toSp() }
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
        BoxWithConstraints(Modifier.weight(1f).height(tall).glass(CircleShape).padding(6.dp)) {
            val each = maxWidth / tabs.size
            val at by androidx.compose.animation.core.animateDpAsState(
                each * tabs.indexOf(current).coerceAtLeast(0),
                androidx.compose.animation.core.spring(dampingRatio = 0.75f, stiffness = 500f), label = "tabHighlight"
            )
            Box(Modifier.offset { androidx.compose.ui.unit.IntOffset(at.roundToPx(), 0) }.width(each).fillMaxHeight().clip(CircleShape).background(opaque(look.pill).copy(alpha = look.pillAlpha)))
            Row(Modifier.fillMaxSize().selectableGroup()) {
                tabs.forEach { t ->
                    val chosen = t == current
                    val color by androidx.compose.animation.animateColorAsState(if (chosen) GlassAccent else opaque(look.secondary), tween(180), label = "tabColor")
                    Column(
                        Modifier.weight(1f).fillMaxHeight().clip(CircleShape).selectable(
                            selected = chosen, role = Role.Tab,
                            interactionSource = remember { MutableInteractionSource() }, indication = null, // the sliding highlight shows the tap
                        ) {
                            haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                            onTab(t)
                        },
                        verticalArrangement = Arrangement.Center,
                        horizontalAlignment = Alignment.CenterHorizontally,
                    ) {
                        Icon(
                            when (t) {
                                Tab.Library -> Icons.Filled.LibraryMusic
                                Tab.Stats -> Icons.Filled.BarChart
                                Tab.Server -> Icons.Filled.Dns
                                Tab.Settings -> Icons.Filled.Settings
                                Tab.Search -> Icons.Filled.Search
                            },
                            contentDescription = null, tint = color, modifier = Modifier.size(24.dp)
                        )
                        Text(t.label, fontSize = label, lineHeight = label * 1.3f, fontWeight = FontWeight.SemiBold, color = color, maxLines = 1)
                    }
                }
            }
        }
        Box(
            Modifier.size(tall).glass(CircleShape).clickable(role = Role.Button) {
                haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                onSearch()
            },
            contentAlignment = Alignment.Center
        ) {
            Icon(Icons.Filled.Search, contentDescription = "Search", tint = MaterialTheme.colorScheme.onBackground, modifier = Modifier.size(27.dp))
        }
    }
}

@Composable
internal fun CenterMessage(text: String, action: String? = null, onAction: () -> Unit = {}) {
    Column(
        Modifier.fillMaxSize().padding(32.dp),
        verticalArrangement = Arrangement.Center,
        horizontalAlignment = Alignment.CenterHorizontally
    ) {
        Text(text, textAlign = TextAlign.Center, color = Secondary)
        if (action != null) {
            Spacer(Modifier.height(16.dp))
            Button(onClick = onAction) { Text(action) }
        }
    }
}

// ---------------- Mini player ----------------

// ---------------- Song row ----------------

@OptIn(ExperimentalFoundationApi::class)
@Composable
internal fun SongRow(
    song: Song,
    groupColor: Color?,
    joinTop: Boolean = false,
    joinBottom: Boolean = false,
    selectionNumber: Int? = null,
    trackNumber: Int? = null,
    subtitle: String? = null,
    onClick: () -> Unit,
    onLongClick: () -> Unit = {},
    trailing: (@Composable () -> Unit)? = null,
    modifier: Modifier = Modifier,
    swipePlaylist: Playlist? = null,
) {
    val haptic = LocalHapticFeedback.current
    val nowPlaying = LocalNowPlaying.current
    val isCurrent = nowPlaying?.mediaId == song.id
    // Swipe right to queue (like the iPhone): a short swipe is Play Next, a long one Add to Queue.
    val queueSwipe = LocalQueueSwipe.current.takeIf { selectionNumber == null }
    val density = androidx.compose.ui.platform.LocalDensity.current
    var rowWidth by remember { mutableStateOf(0f) }
    var drag by remember { mutableStateOf(0f) }
    val nextAt = with(density) { 72.dp.toPx() }
    val queueAt = maxOf(rowWidth * 0.5f, with(density) { 170.dp.toPx() })
    val zone = when { drag >= queueAt -> 2; drag >= nextAt -> 1; else -> 0 }
    LaunchedEffect(zone) { if (zone > 0) haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove) }
    val dragState = androidx.compose.foundation.gestures.rememberDraggableState { delta ->
        drag = (drag + delta).coerceIn(0f, maxOf(rowWidth * 0.85f, nextAt))
    }
    // Offline, songs that can't play now are dimmed.
    val dim = if (Offline.canPlay(song)) 1f else 0.38f
    Box(modifier.fillMaxWidth().height(64.dp).onSizeChanged { rowWidth = it.width.toFloat() }.graphicsLayer { alpha = dim }) {
    if (drag > 0f) {
        val color = when (zone) { 2 -> Color(0xFFFF9500); 1 -> Color(0xFF5856D6); else -> Color.Gray.copy(alpha = 0.5f) }
        Row(
            Modifier.matchParentSize().background(color).padding(start = 20.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Icon(
                if (zone == 2) Icons.AutoMirrored.Filled.QueueMusic else Icons.AutoMirrored.Filled.PlaylistPlay,
                contentDescription = null, tint = Color.White, modifier = Modifier.size(22.dp)
            )
            Spacer(Modifier.width(8.dp))
            Text(if (zone == 2) "Add to Queue" else "Play Next", color = Color.White, fontSize = 15.sp, fontWeight = FontWeight.SemiBold)
        }
    }
    Row(
        Modifier.fillMaxSize()
            .offset { androidx.compose.ui.unit.IntOffset(drag.toInt(), 0) }
            .background(if (drag > 0f) MaterialTheme.colorScheme.background else Color.Transparent)
            .then(
                if (queueSwipe == null) Modifier else Modifier.draggable(
                    dragState, androidx.compose.foundation.gestures.Orientation.Horizontal,
                    onDragStopped = {
                        when (if (drag >= queueAt) 2 else if (drag >= nextAt) 1 else 0) {
                            2 -> queueSwipe.queue(song, swipePlaylist, next = false)
                            1 -> queueSwipe.queue(song, swipePlaylist, next = true)
                        }
                        androidx.compose.animation.core.animate(drag, 0f, animationSpec = androidx.compose.animation.core.spring(stiffness = 600f)) { v, _ -> drag = v }
                    }
                )
            )
            .combinedClickable(
                onClick = onClick,
                onLongClick = { haptic.performHapticFeedback(HapticFeedbackType.LongPress); onLongClick() }
            ),
        verticalAlignment = Alignment.CenterVertically
    ) {
        // Thin colored bar marks songs that are linked into a group.
        GroupBar(groupColor, joinTop, joinBottom)
        Spacer(Modifier.width(12.dp))
        Box(contentAlignment = Alignment.Center) {
            if (trackNumber != null) {
                Box(Modifier.size(width = 32.dp, height = 48.dp), contentAlignment = Alignment.Center) {
                    if (isCurrent) {
                        PlayingBars(nowPlaying?.playing == true, MaterialTheme.colorScheme.primary, Modifier.size(16.dp))
                    } else {
                        Text(if (trackNumber > 0) trackNumber.toString() else "", color = Secondary, fontSize = 15.sp)
                    }
                }
            } else {
                Artwork(song.id, 48.dp)
                if (isCurrent && selectionNumber == null) {
                    Box(
                        Modifier.size(48.dp).clip(RoundedCornerShape(6.dp)).background(Color.Black.copy(alpha = 0.4f)),
                        contentAlignment = Alignment.Center
                    ) {
                        PlayingBars(nowPlaying?.playing == true, Color.White, Modifier.size(18.dp))
                    }
                }
            }
            if (selectionNumber != null) {
                Box(
                    Modifier.size(48.dp).clip(RoundedCornerShape(6.dp)).background(Color.Black.copy(alpha = 0.45f)),
                    contentAlignment = Alignment.Center
                ) {
                    Box(
                        Modifier.size(26.dp).clip(CircleShape).background(AccentFill),
                        contentAlignment = Alignment.Center
                    ) {
                        Text(selectionNumber.toString(), color = Color.White, fontSize = 13.sp, fontWeight = FontWeight.Bold)
                    }
                }
            }
        }
        Spacer(Modifier.width(12.dp))
        Column(Modifier.weight(1f).fillMaxHeight()) {
            Row(Modifier.weight(1f), verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(
                            song.title, maxLines = 1, overflow = TextOverflow.Ellipsis, fontSize = 16.sp,
                            color = if (isCurrent) MaterialTheme.colorScheme.primary else Color.Unspecified,
                            modifier = Modifier.weight(1f, fill = false)
                        )
                        when (Downloads.states[song.id]) {
                            Downloads.State.Done -> {
                                Spacer(Modifier.width(4.dp))
                                Icon(Icons.Filled.DownloadDone, contentDescription = "Downloaded", tint = Secondary, modifier = Modifier.size(14.dp))
                            }
                            Downloads.State.Pending -> {
                                Spacer(Modifier.width(4.dp))
                                Icon(Icons.Filled.Downloading, contentDescription = "Downloading", tint = Secondary, modifier = Modifier.size(14.dp))
                            }
                            else -> if (RemoteLibrary.isRemote(song.id)) {
                                Spacer(Modifier.width(4.dp))
                                Icon(Icons.Outlined.Cloud, contentDescription = "Streaming", tint = Secondary, modifier = Modifier.size(14.dp))
                            }
                        }
                        if (LocalFlagMissing.current && MissingInfo.hasImportantGaps(song)) {
                            Spacer(Modifier.width(4.dp))
                            Icon(Icons.Filled.ErrorOutline, contentDescription = "Missing info", tint = LocalCover.current?.let { opaque(it.bar(MissingColor.rgb())) } ?: MissingColor, modifier = Modifier.size(14.dp))
                        }
                        if (song.id in LocalFavorites.current) {
                            Spacer(Modifier.width(4.dp))
                            Icon(
                                Icons.Filled.Star, contentDescription = "Favorite",
                                tint = MaterialTheme.colorScheme.primary, modifier = Modifier.size(13.dp)
                            )
                        }
                    }
                    val sub = subtitle ?: if (song.album.isBlank()) song.artist else "${song.artist} · ${song.album}"
                    if (sub.isNotEmpty()) Text(sub, maxLines = 1, overflow = TextOverflow.Ellipsis, fontSize = 14.sp, color = Secondary)
                }
                trailing?.invoke()
                Spacer(Modifier.width(8.dp))
            }
            HorizontalDivider(thickness = 0.5.dp, color = MaterialTheme.colorScheme.outlineVariant)
        }
    }
    }
}

/** What a song row's swipe does: Play Next or Add to Queue, with the song's linked group. */
internal class QueueSwipe(private val vm: AppViewModel, private val controller: MediaController?) {
    fun queue(song: Song, playlist: Playlist?, next: Boolean) {
        val songs = vm.withGroup(song, playlist)
        if (next) controller?.playNext(songs) else controller?.addToQueue(songs)
        val linked = if (songs.size > 1) " (with ${songs.size - 1} linked)" else ""
        vm.showSnack((if (next) "Playing next" else "Added to queue") + linked)
    }
}

/** Set by the app so every song row can be swiped to queue it. */
internal val LocalQueueSwipe = androidx.compose.runtime.compositionLocalOf<QueueSwipe?> { null }

/** Marks songs and fields with missing info. */
internal val MissingColor = Color(0xFFFF9F0A)

// ---------------- Linked tab ----------------

@Composable
internal fun LinkedScreen(vm: AppViewModel) {
    val byId = remember(vm.songs) { vm.songs.associateBy { it.id } }
    var picking by remember { mutableStateOf<Pair<LinkGroup, String?>?>(null) }
    var renaming by remember { mutableStateOf<Pair<LinkGroup, String?>?>(null) }
    // The search box: group names, song titles and artists (every typed word must be there).
    var query by rememberSaveable { mutableStateOf("") }
    val searching = query.isNotBlank()
    fun matches(g: LinkGroup): Boolean {
        val songs = g.songIds.mapNotNull { byId[it] }
        return com.linkedplayer.shared.LinkedNames.matches(query, g.name, songs.map { it.title }, songs.map { it.artist })
    }
    val libraryGroups = vm.groups.filter { !searching || matches(it) }
    val playlistsWithLinks = vm.playlists.filter { it.groups.isNotEmpty() }
        .map { p -> p to p.groups.filter { !searching || matches(it) } }
        .filter { it.second.isNotEmpty() }
    // Sections (Everywhere, each playlist) fold away; which ones stay folded is remembered.
    val prefs = LocalContext.current.getSharedPreferences("settings", android.content.Context.MODE_PRIVATE)
    var collapsed by remember { mutableStateOf(prefs.getStringSet("linkedCollapsed", emptySet()).orEmpty().toSet()) }
    fun toggle(key: String) {
        collapsed = if (key in collapsed) collapsed - key else collapsed + key
        prefs.edit().putStringSet("linkedCollapsed", collapsed).apply()
    }

    LazyColumn(Modifier.fillMaxSize(), contentPadding = LocalBars.current) {
        item {
            Column {
                var confirmUnlinkAll by remember { mutableStateOf(false) }
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Box(Modifier.weight(1f)) { LargeTitle("Linked") }
                    if (vm.linkedGroupCount > 0) {
                        RedTextButton("Unlink All", fontSize = 15) { confirmUnlinkAll = true }
                        Spacer(Modifier.width(8.dp))
                    }
                }
                if (confirmUnlinkAll) {
                    val n = vm.linkedGroupCount
                    AlertDialog(
                        onDismissRequest = { confirmUnlinkAll = false },
                        title = { Text("Unlink all songs?") },
                        text = {
                            Text(
                                "Removes all $n linked groups, everywhere and in every playlist, on all your devices " +
                                    "(server sync passes it on). The songs themselves, playlists and favorites stay as they are."
                            )
                        },
                        confirmButton = { RedTextButton("Unlink All") { confirmUnlinkAll = false; vm.unlinkAll() } },
                        dismissButton = { RedTextButton("Cancel") { confirmUnlinkAll = false } },
                    )
                }
                Text(
                    "Linked songs always play back to back, in this order, when you shuffle. " +
                        "Link songs everywhere from Songs, or just inside one playlist from that playlist: " +
                        "long-press a song, tap the others in order, then tap ⋯ → Link (in a playlist: ⋯ → Link in this playlist). " +
                        "Linked songs also stay together when you drag them in a playlist. Tap a group's name to rename it, its color dot to change its color, and a heading to show or hide its groups.",
                    fontSize = 15.sp, color = Secondary,
                    modifier = Modifier.padding(horizontal = 20.dp).padding(bottom = 12.dp)
                )
                if (vm.linkedGroupCount > 0) {
                    SearchField(query, { query = it }, placeholder = "Search groups and songs")
                    Spacer(Modifier.height(8.dp))
                }
            }
        }
        if (searching && libraryGroups.isEmpty() && playlistsWithLinks.isEmpty()) {
            item {
                Text(
                    "No linked groups match. The search looks at group names, song titles and artists.",
                    fontSize = 15.sp, color = Secondary, textAlign = TextAlign.Center,
                    modifier = Modifier.fillMaxWidth().padding(horizontal = 40.dp, vertical = 32.dp)
                )
            }
        }
        if (!searching && vm.groups.isEmpty() && playlistsWithLinks.isEmpty()) {
            item {
                Column(
                    Modifier.fillMaxWidth().padding(top = 48.dp),
                    horizontalAlignment = Alignment.CenterHorizontally
                ) {
                    Icon(Icons.Filled.Link, contentDescription = null, tint = Secondary, modifier = Modifier.size(56.dp))
                    Spacer(Modifier.height(12.dp))
                    Text("Nothing linked yet", fontSize = 20.sp, fontWeight = FontWeight.SemiBold)
                    Text(
                        "Link songs that belong together, like an intro and the song after it.",
                        fontSize = 15.sp, color = Secondary, textAlign = TextAlign.Center,
                        modifier = Modifier.padding(horizontal = 40.dp, vertical = 6.dp)
                    )
                }
            }
        }
        // While searching, every section with a match is open.
        if (libraryGroups.isNotEmpty()) {
            val open = searching || "everywhere" !in collapsed
            item(key = "header-everywhere") {
                LinkedSectionHeader("Everywhere", libraryGroups.size, open) { toggle("everywhere") }
            }
            if (open) {
                itemsIndexed(libraryGroups, key = { _, g -> g.id }) { _, group ->
                    val i = vm.groups.indexOfFirst { it.id == group.id }
                    Box(Modifier.animateItem()) {
                        GroupCard(vm, group, groupColor(vm, i, group), byId, null, { renaming = group to null }) { picking = group to null }
                    }
                }
            }
        }
        playlistsWithLinks.forEach { (p, list) ->
            val open = searching || p.id !in collapsed
            item(key = "header-" + p.id) {
                LinkedSectionHeader("In \"${p.name}\"", list.size, open) { toggle(p.id) }
            }
            if (open) {
                itemsIndexed(list, key = { _, g -> p.id + g.id }) { _, group ->
                    val i = p.groups.indexOfFirst { it.id == group.id }
                    Box(Modifier.animateItem()) {
                        GroupCard(vm, group, groupColor(vm, vm.groups.size + i, group), byId, p.id, { renaming = group to p.id }) { picking = group to p.id }
                    }
                }
            }
        }
        item { Spacer(Modifier.height(24.dp)) }
    }

    renaming?.let { (group, playlistId) ->
        RenameGroupDialog(vm, group, playlistId, byId) { renaming = null }
    }
    picking?.let { (group, playlistId) ->
        GroupColorPickerDialog(
            current = group.color,
            songIds = group.songIds,
            onPick = { color -> vm.setGroupColor(group.id, color, playlistId); picking = null },
            onDismiss = { picking = null }
        )
    }
}

/** A section title on the Linked page; tap it to show or hide that section's groups. */
@Composable
private fun LinkedSectionHeader(text: String, count: Int, expanded: Boolean, onToggle: () -> Unit) {
    val turn by androidx.compose.animation.core.animateFloatAsState(if (expanded) 90f else 0f, label = "chevron")
    val haptic = LocalHapticFeedback.current
    Row(
        Modifier.fillMaxWidth()
            .clickable { haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove); onToggle() }
            .padding(start = 20.dp, end = 16.dp, top = 16.dp, bottom = 4.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Text(
            text, fontSize = 20.sp, fontWeight = FontWeight.Bold, maxLines = 1, overflow = TextOverflow.Ellipsis,
            modifier = Modifier.weight(1f, fill = false)
        )
        Spacer(Modifier.width(8.dp))
        Text(if (count == 1) "1 group" else "$count groups", fontSize = 14.sp, color = Secondary)
        Spacer(Modifier.weight(1f))
        Icon(
            Icons.AutoMirrored.Filled.KeyboardArrowRight, contentDescription = if (expanded) "Hide" else "Show",
            tint = Secondary, modifier = Modifier.graphicsLayer { rotationZ = turn }
        )
    }
}

/** Rename a linked group; an empty name (or Use Automatic Name) goes back to the one made from its songs. */
@Composable
internal fun RenameGroupDialog(vm: AppViewModel, group: LinkGroup, playlistId: String?, byId: Map<Long, Song>, onDismiss: () -> Unit) {
    val automatic = com.linkedplayer.shared.LinkedNames.auto(group.songIds.mapNotNull { byId[it]?.title })
    var text by remember { mutableStateOf(group.name.orEmpty()) }
    fun done(name: String?) { vm.renameGroup(group.id, name, playlistId); onDismiss() }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Rename Linked Group") },
        text = {
            Column {
                OutlinedTextField(
                    text, { text = it }, singleLine = true,
                    placeholder = { Text(automatic, maxLines = 1, overflow = TextOverflow.Ellipsis) },
                    modifier = Modifier.fillMaxWidth()
                )
                Spacer(Modifier.height(8.dp))
                Text("Leave it empty to name the group after its songs.", fontSize = 13.sp, color = Secondary)
                if (group.name != null) {
                    Spacer(Modifier.height(4.dp))
                    RedTextButton("Use Automatic Name", fontSize = 14) { done(null) }
                }
            }
        },
        confirmButton = { RedTextButton("Rename") { done(text) } },
        dismissButton = { RedTextButton("Cancel", onClick = onDismiss) },
    )
}

/** One linked group: name (tap to rename), color dot (tap to recolor), its songs in order with move buttons, and Unlink. */
@Composable
internal fun GroupCard(
    vm: AppViewModel,
    group: LinkGroup,
    color: Color,
    byId: Map<Long, Song>,
    playlistId: String?,
    onRename: () -> Unit,
    onPickColor: () -> Unit,
) {
    val name = com.linkedplayer.shared.LinkedNames.shown(group.name, group.songIds.mapNotNull { byId[it]?.title })
    val place = vm.playlists.firstOrNull { it.id == playlistId }?.name ?: "Library"

    Column(Modifier.fillMaxWidth().padding(top = 12.dp)) {
        Row(
            Modifier.fillMaxWidth().padding(start = 12.dp, end = 8.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Box(
                Modifier.size(28.dp).clip(CircleShape).clickable(onClick = onPickColor),
                contentAlignment = Alignment.Center
            ) {
                Box(Modifier.size(12.dp).clip(CircleShape).background(color))
            }
            Column(Modifier.weight(1f).clip(RoundedCornerShape(8.dp)).clickable(onClick = onRename).padding(vertical = 2.dp)) {
                Text(name, fontSize = 16.sp, fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis)
                Text(
                    songCount(group.songIds.size) + " · " + place + if (group.color != null) " · custom color" else "",
                    fontSize = 13.sp, color = Secondary, maxLines = 1, overflow = TextOverflow.Ellipsis
                )
            }
            RedTextButton("Unlink", fontSize = 13) { vm.unlinkGroup(group.id, playlistId) }
        }
        group.songIds.forEachIndexed { i, id ->
            val song = byId[id]
            Row(Modifier.fillMaxWidth().height(60.dp), verticalAlignment = Alignment.CenterVertically) {
                GroupBar(color, joinTop = i > 0, joinBottom = i < group.songIds.lastIndex, inset = 8.dp)
                Spacer(Modifier.width(12.dp))
                Text("${i + 1}", Modifier.width(20.dp), color = Secondary, fontSize = 15.sp)
                Artwork(id, 44.dp)
                Spacer(Modifier.width(12.dp))
                Column(Modifier.weight(1f)) {
                    Text(song?.title ?: "Missing song", maxLines = 1, overflow = TextOverflow.Ellipsis, fontSize = 16.sp)
                    if (song != null) {
                        Text(song.artist, maxLines = 1, overflow = TextOverflow.Ellipsis, fontSize = 14.sp, color = Secondary)
                    }
                }
                IconButton(onClick = { vm.moveInGroup(group.id, i, -1, playlistId) }, enabled = i > 0) {
                    Icon(Icons.Filled.KeyboardArrowUp, contentDescription = "Move up")
                }
                IconButton(onClick = { vm.moveInGroup(group.id, i, 1, playlistId) }, enabled = i < group.songIds.lastIndex) {
                    Icon(Icons.Filled.KeyboardArrowDown, contentDescription = "Move down")
                }
            }
        }
    }
}

// ---------------- Last.fm tab ----------------

@Composable
internal fun LastFmSection(vm: AppViewModel) {
    LaunchedEffect(Unit) { vm.lastFm.refresh() }
    var user by rememberSaveable { mutableStateOf("") }
    var password by remember { mutableStateOf("") }
    var usePassword by rememberSaveable { mutableStateOf(false) }

    Column(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(horizontal = 20.dp)) {
            when {
                !vm.lastFm.client.isConfigured -> Text(
                    "Scrobbling isn't set up in this build. Add your Last.fm API key and secret (see the README), then rebuild the app.",
                    color = Secondary, fontSize = 15.sp
                )

                vm.lastFm.user != null -> {
                    Surface(shape = RoundedCornerShape(12.dp), color = MaterialTheme.colorScheme.surfaceVariant) {
                        Column(Modifier.fillMaxWidth().padding(16.dp)) {
                            Text("Scrobbling as ${vm.lastFm.user}", fontSize = 17.sp, fontWeight = FontWeight.SemiBold)
                            Spacer(Modifier.height(4.dp))
                            Text("Waiting to send: ${vm.lastFm.pendingScrobbles}", fontSize = 15.sp, color = Secondary)
                        }
                    }
                    Spacer(Modifier.height(8.dp))
                    Text(
                        "Songs scrobble after you've played half of them or 4 minutes, whichever comes first. " +
                            "Songs under 30 seconds don't scrobble.",
                        fontSize = 13.sp, color = Secondary
                    )
                    Spacer(Modifier.height(16.dp))
                    Row {
                        PillButton("Send now", Icons.Filled.CloudUpload, Modifier.weight(1f), enabled = !vm.lastFm.busy) {
                            vm.lastFm.sendPendingScrobbles()
                        }
                        Spacer(Modifier.width(12.dp))
                        PillButton("Log out", Icons.AutoMirrored.Filled.Logout, Modifier.weight(1f)) { vm.lastFm.logout() }
                    }
                    Spacer(Modifier.height(12.dp))
                    PillButton(
                        "Sync loved tracks and favorites", Icons.Filled.Sync, Modifier.fillMaxWidth(),
                        enabled = !vm.lastFm.busy
                    ) { vm.lastFm.syncLovedTracks() }
                    Text(
                        "Loved tracks on this phone are added to Favorite Songs, and your favorites are loved on Last.fm. Nothing is removed.",
                        fontSize = 13.sp, color = Secondary, modifier = Modifier.padding(top = 6.dp)
                    )
                }

                vm.lastFm.signInUrl != null -> {
                    val ctx = LocalContext.current
                    Text("Waiting for Last.fm…", fontSize = 17.sp, fontWeight = FontWeight.SemiBold)
                    Spacer(Modifier.height(4.dp))
                    Text(
                        "Allow access on the Last.fm page. You'll come back here by yourself once it's done.",
                        fontSize = 13.sp, color = Secondary
                    )
                    Spacer(Modifier.height(12.dp))
                    LinearProgressIndicator(Modifier.fillMaxWidth())
                    Spacer(Modifier.height(12.dp))
                    Row {
                        PillButton("Open again", Icons.AutoMirrored.Filled.OpenInNew, Modifier.weight(1f)) {
                            vm.lastFm.signInUrl?.let { openInBrowser(ctx, it) }
                        }
                        Spacer(Modifier.width(12.dp))
                        PillButton("Cancel", Icons.Filled.Close, Modifier.weight(1f)) { vm.lastFm.cancelSignIn() }
                    }
                }

                !usePassword -> {
                    val ctx = LocalContext.current
                    Button(
                        onClick = { vm.lastFm.startSignIn { openInBrowser(ctx, it) } },
                        enabled = !vm.lastFm.busy,
                        modifier = Modifier.fillMaxWidth().height(50.dp),
                        shape = RoundedCornerShape(12.dp),
                        colors = ButtonDefaults.buttonColors(containerColor = LastFmRed, contentColor = Color.White),
                    ) {
                        Text("Sign in with Last.fm", fontWeight = FontWeight.SemiBold, fontSize = 16.sp)
                    }
                    Spacer(Modifier.height(8.dp))
                    Text(
                        "Opens Last.fm in your browser, where you allow Linked Player to scrobble. Your password stays with Last.fm.",
                        fontSize = 13.sp, color = Secondary
                    )
                    Text(
                        "Sign in with username and password instead",
                        fontSize = 13.sp, color = MaterialTheme.colorScheme.primary,
                        modifier = Modifier.padding(top = 10.dp).clickable { usePassword = true }
                    )
                }

                else -> {
                    OutlinedTextField(
                        value = user, onValueChange = { user = it },
                        label = { Text("Username") }, singleLine = true,
                        modifier = Modifier.fillMaxWidth()
                    )
                    Spacer(Modifier.height(8.dp))
                    OutlinedTextField(
                        value = password, onValueChange = { password = it },
                        label = { Text("Password") }, singleLine = true,
                        visualTransformation = PasswordVisualTransformation(),
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password),
                        modifier = Modifier.fillMaxWidth()
                    )
                    Spacer(Modifier.height(16.dp))
                    PillButton(
                        "Log in", Icons.AutoMirrored.Filled.Login, Modifier.fillMaxWidth(),
                        enabled = !vm.lastFm.busy && user.isNotBlank() && password.isNotBlank()
                    ) { vm.lastFm.login(user, password); password = "" }
                    Spacer(Modifier.height(8.dp))
                    Text(
                        "Your password is only sent to Last.fm to sign in. It isn't saved on your phone.",
                        fontSize = 13.sp, color = Secondary
                    )
                    Text(
                        "Sign in through the Last.fm website instead",
                        fontSize = 13.sp, color = MaterialTheme.colorScheme.primary,
                        modifier = Modifier.padding(top = 10.dp).clickable { usePassword = false }
                    )
                }
            }

            if (vm.lastFm.busy) {
                Spacer(Modifier.height(16.dp))
                CircularProgressIndicator()
            }
            vm.lastFm.status?.let {
                Spacer(Modifier.height(16.dp))
                Text(it, color = MaterialTheme.colorScheme.primary, fontSize = 15.sp)
            }
        }
    }
}

/** Runs [action] when the user taps the tab they're already on ([count] goes up each time). */
@Composable
internal fun OnTabReselect(count: Int, action: suspend () -> Unit) {
    var handled by rememberSaveable { mutableIntStateOf(count) }
    LaunchedEffect(count) {
        if (count != handled) {
            handled = count
            action()
        }
    }
}

private val LastFmRed = Color(0xFFD51007)

/** Opens [url] in a Chrome custom tab (or any browser), on top of the app. */
internal fun openInBrowser(context: android.content.Context, url: String) {
    val uri = android.net.Uri.parse(url)
    try {
        androidx.browser.customtabs.CustomTabsIntent.Builder().setShowTitle(true).build().launchUrl(context, uri)
    } catch (e: Exception) {
        runCatching {
            context.startActivity(android.content.Intent(android.content.Intent.ACTION_VIEW, uri).addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK))
        }
    }
}

/** "3.4 MB", "48 MB" or "1.2 GB". */
internal fun sizeText(bytes: Long): String {
    val mb = bytes / (1024.0 * 1024.0)
    return if (mb >= 1024) "%.1f GB".format(mb / 1024) else if (mb >= 10) "%.0f MB".format(mb) else "%.1f MB".format(mb)
}
