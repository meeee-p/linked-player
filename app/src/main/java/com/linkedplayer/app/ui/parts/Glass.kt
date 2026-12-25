package com.linkedplayer.app.ui.parts

import android.content.Context
import android.os.Build
import android.util.LruCache
import android.view.WindowManager
import androidx.compose.animation.Crossfade
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.graphics.ColorMatrix
import androidx.compose.ui.graphics.FilterQuality
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.coerceAtLeast
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.ContextCompat
import com.linkedplayer.app.library.ArtColors
import com.linkedplayer.app.library.ArtLoader
import com.linkedplayer.app.library.Playlist
import com.linkedplayer.app.library.PlaylistArt
import com.linkedplayer.shared.CoverColors
import com.linkedplayer.shared.CoverPage
import com.linkedplayer.shared.DebugLog
import dev.chrisbanes.haze.HazeInput
import dev.chrisbanes.haze.HazeState
import dev.chrisbanes.haze.blur.HazeBlurStyle
import dev.chrisbanes.haze.blur.HazeColorEffect
import dev.chrisbanes.haze.blur.hazeBlur
import dev.chrisbanes.haze.hazeSource
import dev.chrisbanes.haze.rememberHazeState
import java.util.function.Consumer
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

// Liquid Glass: the floating bars and round buttons, frosted over whatever scrolls behind them.
// Only bars and a few buttons blur (never list rows). The colors are in GlassColors.kt.

/** What glass blurs: the page behind it. Null where nothing scrolls behind (glass is then a tint). */
internal val LocalGlass = compositionLocalOf<HazeState?> { null }

/** False on Android 11 and older, and while the phone has blur turned off (accessibility, battery saver). */
internal val LocalBlurOn = staticCompositionLocalOf { false }

/**
 * The space the floating bars cover: the status bar (plus a page's own top bar) above, the mini
 * player and tabs below. Lists use it as their content padding, so rows scroll behind the glass but
 * the first and last ones can always be scrolled clear of it.
 */
internal val LocalBars = compositionLocalOf { PaddingValues(0.dp) }

/** The color of icons in a glass bar; null outside one (icons then use their usual color). */
internal val LocalBarTint = compositionLocalOf<Color?> { null }

/** The height of a page's top bar (back button, actions). */
internal val TOP_BAR = 56.dp

/** The tab bar's height, and the gaps around and between the floating bars. */
private val TAB_BAR = 64.dp
internal val BAR_GAP = 8.dp

/** How far above the bars the page starts to fade; lists end this much higher, clear of the fade. */
internal val BAR_FADE = 32.dp

/** The tab bar's height with the phone's font size: taller when the labels are larger. */
internal val tabBarHeight: Dp
    @Composable get() = TAB_BAR + with(LocalDensity.current) { (15.sp.toDp() - 15.dp).coerceAtLeast(0.dp) }

internal fun opaque(rgb: Int): Color = Color(0xFF000000.toInt() or rgb)
internal fun Color.rgb(): Int = toArgb() and 0xFFFFFF

internal val isDark: Boolean @Composable get() = MaterialTheme.colorScheme.background.luminance() < 0.5f
internal val glassLook: GlassColors.Look
    @Composable get() {
        val look = if (isDark) GlassColors.Dark else GlassColors.Light
        val tone = PageTone.rgb ?: return look
        // Now Playing is always dark, also over a light page.
        if (look.dark != (CoverColors.luminance(tone) < 0.5)) return look
        return remember(look, tone) { look.over(tone) }
    }

/** Secondary text on the mini player's glass, readable over anything behind it. */
internal val GlassSecondary: Color
    @Composable get() {
        val look = glassLook
        return remember(look) { opaque(GlassColors.legible(look.secondary, GlassColors.behindText(look, GlassColors.FADE_PLAYER))) }
    }

/** The accent as text or an icon on the chosen tab. */
internal val GlassAccent: Color
    @Composable get() {
        val look = glassLook
        val accent = AccentColor
        return remember(look, accent) {
            opaque(GlassColors.legible(accent.rgb(), GlassColors.behindText(look, GlassColors.FADE_TABS, onPill = true)))
        }
    }

/** The accent as a solid button's color, deep enough for white text. */
internal val AccentFill: Color
    @Composable get() {
        val accent = AccentColor
        return remember(accent) { opaque(GlassColors.legible(accent.rgb(), GlassColors.WHITE)) }
    }

/** Follows the phone: blur is off before Android 12, and whenever the system turns blurs off. */
@Composable
internal fun rememberBlurOn(): Boolean {
    if (Build.VERSION.SDK_INT < 31) return false
    val ctx = LocalContext.current
    val windows = remember(ctx) { ctx.getSystemService(Context.WINDOW_SERVICE) as WindowManager }
    var on by remember { mutableStateOf(windows.isCrossWindowBlurEnabled) }
    DisposableEffect(windows) {
        val listener = Consumer<Boolean> { on = it }
        windows.addCrossWindowBlurEnabledListener(ContextCompat.getMainExecutor(ctx), listener)
        onDispose { windows.removeCrossWindowBlurEnabledListener(listener) }
    }
    LaunchedEffect(on) { DebugLog.info("glass", if (on) "Blur on" else "Blur off (the phone has it turned off)") }
    return on
}

/** The light catching the glass's edge: brighter at the top. */
private fun edge(dark: Boolean): Brush =
    if (dark) Brush.verticalGradient(listOf(Color.White.copy(alpha = 0.34f), Color.White.copy(alpha = 0.10f)))
    else Brush.verticalGradient(listOf(Color.White.copy(alpha = 0.9f), Color.Black.copy(alpha = 0.10f)))

/** Frosted glass over the page behind ([LocalGlass]); nearly solid where blur isn't available. */
@Composable
internal fun Modifier.glass(shape: Shape): Modifier {
    val source = LocalGlass.current
    val blur = LocalBlurOn.current && source != null
    val look = glassLook
    val dark = look.dark
    val style = remember(look) {
        HazeBlurStyle {
            blurRadius(16.dp)
            noiseFactor(0f)
            backgroundColor(opaque(look.page))
            // A little extra color in what's behind, like Apple's glass, then the tint.
            colorEffects(
                listOf(
                    HazeColorEffect.colorFilter(ColorFilter.colorMatrix(ColorMatrix().apply { setToSaturation(1.5f) })),
                    HazeColorEffect.tint(opaque(look.tint).copy(alpha = look.alpha)),
                )
            )
        }
    }
    val fill = if (blur) Modifier.hazeBlur(HazeInput.Sources(source!!), style)
    else Modifier.background(opaque(look.tint).copy(alpha = GlassColors.SOLID_ALPHA))
    return clip(shape).then(fill).border(0.75.dp, remember(dark) { edge(dark) }, shape)
}

/**
 * Glass inside a page (Shuffle, Now Playing's buttons): a clear tint with the same edge. What's
 * behind it is already smooth, so there's nothing to blur.
 */
@Composable
internal fun Modifier.clearGlass(shape: Shape, dark: Boolean = isDark): Modifier =
    clip(shape)
        .background(if (dark) Color.White.copy(alpha = 0.12f) else Color.Black.copy(alpha = 0.06f))
        .border(0.75.dp, remember(dark) { edge(dark) }, shape)

/**
 * A page with a floating top bar. With [under], the page scrolls behind the bar (its list must use
 * [LocalBars] as content padding); without, it starts below it, for pages whose letter headers
 * stick to the top. [scrolled] fades the page out behind the bar, so the bar stays readable.
 */
@Composable
internal fun GlassPage(
    bar: @Composable () -> Unit,
    scrolled: Boolean = false,
    under: Boolean = true,
    behind: @Composable () -> Unit = {},
    content: @Composable BoxScope.() -> Unit,
) {
    val bars = LocalBars.current
    val top = bars.calculateTopPadding()
    val bottom = bars.calculateBottomPadding()
    val glass = rememberHazeState()
    val page = MaterialTheme.colorScheme.background
    val fade by animateFloatAsState(if (scrolled) 1f else 0f, tween(180), label = "topFade")
    Box(Modifier.fillMaxSize()) {
        Box(Modifier.fillMaxSize().hazeSource(glass)) {
            behind()
            CompositionLocalProvider(
                LocalBars provides if (under) PaddingValues(top = top + TOP_BAR, bottom = bottom) else PaddingValues(bottom = bottom)
            ) {
                Box(Modifier.fillMaxSize().padding(top = if (under) 0.dp else top + TOP_BAR), content = content)
            }
            if (under) Box(
                Modifier.fillMaxWidth().height(top + TOP_BAR + 24.dp).drawBehind {
                    if (fade > 0f) drawRect(
                        Brush.verticalGradient(
                            0f to page.copy(alpha = 0.94f * fade),
                            0.5f to page.copy(alpha = 0.88f * fade), // the title sits here, on no glass of its own
                            1f to page.copy(alpha = 0f),
                        )
                    )
                }
            )
        }
        CompositionLocalProvider(LocalGlass provides glass, LocalBarTint provides MaterialTheme.colorScheme.onBackground) {
            Box(Modifier.keepTaps().padding(top = top).fillMaxWidth().height(TOP_BAR), contentAlignment = Alignment.Center) { bar() }
        }
    }
}

/** Fades the page out towards the bottom, behind the mini player and tabs ([barsHeight] tall in all). */
@Composable
internal fun BoxScope.BottomFade(barsHeight: Dp, tabsHeight: Dp) {
    val page by androidx.compose.animation.animateColorAsState(opaque(glassLook.page), tween(400), label = "bottomFade")
    val soft = BAR_FADE
    Box(
        Modifier.align(Alignment.BottomCenter).fillMaxWidth().height(barsHeight + soft).drawBehind {
            val total = size.height
            val tabs = ((total - tabsHeight.toPx()) / total).coerceIn(0f, 1f)
            val bars = (soft.toPx() / total).coerceAtMost(tabs)
            // Only tabs showing: they start right where the bars do.
            val atBars = if (barsHeight <= tabsHeight) GlassColors.FADE_TABS else GlassColors.FADE_PLAYER
            drawRect(
                Brush.verticalGradient(
                    0f to page.copy(alpha = 0f),
                    bars to page.copy(alpha = atBars),
                    tabs to page.copy(alpha = GlassColors.FADE_TABS),
                    1f to page.copy(alpha = 0.85f),
                )
            )
        }
    )
}

/** A floating bar's empty parts take their taps, so they never reach a song hidden behind it. */
internal fun Modifier.keepTaps(): Modifier = pointerInput(Unit) { detectTapGestures { } }

/** What the bars of a [GlassPage] will cover, for code that runs outside its content (drag scrolling). */
@Composable
internal fun barsWithTop(): PaddingValues {
    val bars = LocalBars.current
    return PaddingValues(top = bars.calculateTopPadding() + TOP_BAR, bottom = bars.calculateBottomPadding())
}

/** A round glass button's size and look, for one icon. */
@Composable
internal fun Modifier.glassCircle(): Modifier = size(44.dp).glass(CircleShape)

/** A background made from a cover ([ArtColors.picture]), stretched over the space it's given. Fades in when ready. */
@Composable
internal fun ColorWash(wash: ImageBitmap?, modifier: Modifier = Modifier) {
    Crossfade(wash, modifier, animationSpec = tween(600), label = "wash") { w ->
        if (w != null) Image(w, contentDescription = null, modifier = Modifier.fillMaxSize(), contentScale = ContentScale.FillBounds, filterQuality = FilterQuality.High)
        else Box(Modifier.fillMaxSize())
    }
}

/** Now Playing's background for a song's cover; null until it's ready, or when there's no cover. */
@Composable
internal fun rememberNowPlayingWash(songId: Long?): ImageBitmap? {
    val ctx = LocalContext.current
    val wash by produceState<ImageBitmap?>(null, songId, ArtCache.version) {
        value = songId?.let { id ->
            withContext(Dispatchers.IO) {
                runCatching { ArtColors.nowPlaying(ctx, id)?.asImageBitmap() }
                    .onFailure { DebugLog.warn("glass", "Couldn't make the background colors for song $id: ${it.message}") }
                    .getOrNull()
            }
        }
    }
    return wash
}

// ---- Album and playlist pages in their cover's colors (as in Apple Music) ----

/** What a page's colors come from: a song's cover, a playlist's own image, or one plain color. */
internal sealed interface CoverSource {
    data class OfSong(val id: Long?) : CoverSource
    data class OfPlaylist(val playlist: Playlist) : CoverSource
    data class Plain(val rgb: Int) : CoverSource
}

/** A page's colors, with its background ready to draw. */
internal class CoverLook(val colors: CoverPage, val wash: ImageBitmap)

/** The colors of the page inside a [CoverThemed]; null on every other page. */
internal val LocalCover = compositionLocalOf<CoverPage?> { null }

/** The open page's color behind the floating bars, so it doesn't fade to black (or white) there; null for a plain page. */
internal object PageTone {
    /** The pages on screen, newest last: two while one slides over the other. */
    private val open = mutableStateListOf<Pair<Any, Int?>>()
    val rgb: Int? get() = open.lastOrNull()?.second

    fun set(page: Any, color: Int?) {
        val at = open.indexOfFirst { it.first === page }
        if (at >= 0) open[at] = page to color else open.add(page to color)
    }

    /** Called when a page has left the screen; the color goes back to the page still open, if any. */
    fun clear(page: Any) { open.removeAll { it.first === page } }
}

/** Colors of the last few pages, so going back to one doesn't flash the plain background first. */
private val recentLooks = LruCache<List<Any?>, CoverLook>(12)

/** The colors for a page; null until they're ready, or when there's no cover (the page then stays plain). */
@Composable
internal fun rememberCoverLook(source: CoverSource): CoverLook? {
    val ctx = LocalContext.current
    val dark = isDark
    val accent = AccentColor.rgb()
    val key = when (source) {
        is CoverSource.OfSong -> source
        is CoverSource.Plain -> source
        // Not the whole playlist: adding a song mustn't make the page's colors blink.
        is CoverSource.OfPlaylist -> source.playlist.let { if (it.artVersion != 0L) "${it.id}:${it.artVersion}" else CoverSource.OfSong(it.songIds.firstOrNull()) }
    }
    val all = listOf(key, dark, accent, ArtCache.version)
    var look by remember { mutableStateOf<CoverLook?>(recentLooks.get(all)) }
    LaunchedEffect(all) {
        look = recentLooks.get(all) ?: withContext(Dispatchers.IO) {
            runCatching {
                val pixels = when (source) {
                    is CoverSource.Plain -> IntArray(CoverColors.SIDE * CoverColors.SIDE) { source.rgb }
                    is CoverSource.OfSong -> source.id?.let { ArtLoader.load(ctx, it, 200) }?.let(ArtColors::small)
                    is CoverSource.OfPlaylist -> source.playlist.let { p ->
                        (if (p.artVersion != 0L) PlaylistArt.load(ctx, p, 200)?.asAndroidBitmap() else null)
                            ?: p.songIds.firstOrNull()?.let { ArtLoader.load(ctx, it, 200) }
                    }?.let(ArtColors::small)
                }
                pixels?.let { CoverColors.page(it, dark, accent) }?.let { CoverLook(it, ArtColors.picture(it.pixels).asImageBitmap()) }
                    ?.also { recentLooks.put(all, it) }
            }.onFailure { DebugLog.warn("glass", "Couldn't make the page's colors: ${it.message}") }.getOrNull()
        }
    }
    return look
}

/**
 * Gives everything in [content] (a [GlassPage]) the page's own colors: titles, artists, lines, the
 * accent. They're all readable on every spot of the background (see [CoverColors]). Without a
 * [look] the page keeps the app's colors.
 */
@Composable
internal fun CoverThemed(look: CoverLook?, content: @Composable () -> Unit) {
    val c = look?.colors
    val page = remember { Any() }
    SideEffect { PageTone.set(page, c?.behindBars) }
    DisposableEffect(page) { onDispose { PageTone.clear(page) } }
    val base = MaterialTheme.colorScheme
    val scheme = if (c == null) base else remember(c, base) {
        base.copy(
            background = opaque(c.page), onBackground = opaque(c.text), onSurface = opaque(c.text),
            onSurfaceVariant = opaque(c.secondary), primary = opaque(c.accent),
            outlineVariant = opaque(c.line), surfaceVariant = opaque(c.field),
        )
    }
    CompositionLocalProvider(LocalCover provides c) {
        MaterialTheme(colorScheme = scheme, typography = MaterialTheme.typography, shapes = MaterialTheme.shapes, content = content)
    }
}

/** The whole page's background in its cover's colors, for [GlassPage]'s `behind`. It stays put while the page scrolls. */
@Composable
internal fun CoverBackground(look: CoverLook?) = ColorWash(look?.wash, Modifier.fillMaxSize())
