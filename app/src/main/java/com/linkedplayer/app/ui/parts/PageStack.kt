package com.linkedplayer.app.ui.parts

import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.grid.LazyGridState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowLeft
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.SaveableStateHolder
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

/** True for the pages while Now Playing covers them. */
internal val LocalCovered = compositionLocalOf { false }

/** Back, on a page: not while Now Playing covers it, which Back closes first. */
@Composable
internal fun PageBackHandler(enabled: Boolean, onBack: () -> Unit) = BackHandler(enabled && !LocalCovered.current, onBack)

/**
 * Pages opened on top of each other, like Apple Music: Library > Artists > an artist > an album.
 * [routes] says which are open, the one on screen last; empty is the first page. They are plain
 * strings, so they survive rotation.
 */
@Stable
internal class PageStack(routes: MutableState<List<String>>, internal val kept: SaveableStateHolder) {
    var routes by routes
        private set

    fun open(route: String) { routes = routes + route }

    /** Back to the page before. The page you leave forgets its place; the ones below kept theirs. */
    fun back() { kept.removeState(key(routes)); routes = routes.dropLast(1) }

    fun home() { routes.indices.forEach { kept.removeState(key(routes.take(it + 1))) }; routes = emptyList() }

    companion object {
        /** What a page's state is kept under: its whole path, so the same page at two depths stays apart. */
        fun key(pages: List<String>): String = pages.joinToString("\n")
    }
}

/**
 * The pages of a tab, or of a dialog. Android's back goes a page back. Tapping the tab you're on
 * ([reselect] goes up) goes to the first page, or runs [atHome] when it's already showing.
 */
@Composable
internal fun rememberPageStack(reselect: Int = 0, atHome: suspend () -> Unit = {}): PageStack {
    val routes = rememberSaveable { mutableStateOf(listOf<String>()) }
    val kept = rememberSaveableStateHolder()
    val stack = remember { PageStack(routes, kept) }
    var handled by remember { mutableIntStateOf(reselect) }
    LaunchedEffect(reselect) {
        if (reselect == handled) return@LaunchedEffect
        handled = reselect
        if (stack.routes.isEmpty()) atHome() else stack.home()
    }
    PageBackHandler(enabled = stack.routes.isNotEmpty()) { stack.back() }
    return stack
}

/** Shows the page on top of [stack]. Pages slide in from the right going deeper, and out to the right going back. */
@Composable
internal fun Pages(stack: PageStack, page: @Composable (routes: List<String>) -> Unit) = AnimatedContent(
    targetState = stack.routes,
    modifier = Modifier.fillMaxSize(),
    transitionSpec = {
        // Going back, the pages move the other way.
        val deeper = targetState.size >= initialState.size
        val from: (Int) -> Int = { if (deeper) it else -it / 4 }
        val to: (Int) -> Int = { if (deeper) -it / 4 else it }
        (slideInHorizontally(tween(320), from) + fadeIn(tween(320))) togetherWith (slideOutHorizontally(tween(320), to) + fadeOut(tween(200)))
    },
    label = "pages",
) { routes ->
    stack.kept.SaveableStateProvider(PageStack.key(routes)) {
        Box(Modifier.fillMaxSize().background(MaterialTheme.colorScheme.background)) { page(routes) }
    }
}

/**
 * A page's floating top bar (inside a [GlassPage]): a round glass back button, the page's title
 * once its big one has scrolled away ([showTitle]), and its [actions] together in a glass capsule.
 */
@Composable
internal fun GlassBar(
    back: () -> Unit,
    backLabel: String,
    title: String? = null,
    showTitle: Boolean = false,
    actions: (@Composable RowScope.() -> Unit)? = null,
) {
    Row(Modifier.fillMaxWidth().height(TOP_BAR).padding(horizontal = 14.dp), verticalAlignment = Alignment.CenterVertically) {
        IconButton(onClick = back, modifier = Modifier.glassCircle()) {
            Icon(
                Icons.AutoMirrored.Filled.KeyboardArrowLeft, contentDescription = "Back to $backLabel",
                tint = MaterialTheme.colorScheme.onBackground, modifier = Modifier.size(28.dp)
            )
        }
        // Between the buttons, however many there are, so a long title never runs under them.
        Box(Modifier.weight(1f).padding(horizontal = 10.dp), contentAlignment = Alignment.Center) {
            // By its full name: inside a Row, the short one is another function.
            androidx.compose.animation.AnimatedVisibility(
                visible = showTitle && title != null,
                enter = fadeIn(tween(200)) + slideInVertically(tween(200)) { it / 3 },
                exit = fadeOut(tween(150)),
            ) {
                Text(
                    title.orEmpty(), fontSize = 17.sp, fontWeight = FontWeight.SemiBold, color = MaterialTheme.colorScheme.onBackground,
                    maxLines = 1, overflow = TextOverflow.Ellipsis
                )
            }
        }
        if (actions != null) Row(
            Modifier.height(44.dp).glass(CircleShape), verticalAlignment = Alignment.CenterVertically, content = actions
        ) else Spacer(Modifier.width(44.dp)) // keeps the title in the middle
    }
}

/** True once a list has moved at all: the page then fades out behind its floating top bar. */
@Composable internal fun LazyListState.scrolled() = movedPast(8)
@Composable internal fun LazyGridState.scrolled() = movedPast(8)

/** True once a list has scrolled past its big title. */
@Composable internal fun LazyListState.pastTitle() = movedPast(120)
@Composable internal fun LazyGridState.pastTitle() = movedPast(120)

/** True once a list has scrolled past its first item (a cover, with its title under it). */
@Composable
internal fun LazyListState.pastHeader() = remember(this) { derivedStateOf { firstVisibleItemIndex > 0 } }.value

@Composable
private fun LazyListState.movedPast(px: Int) =
    remember(this) { derivedStateOf { firstVisibleItemIndex > 0 || firstVisibleItemScrollOffset > px } }.value

@Composable
private fun LazyGridState.movedPast(px: Int) =
    remember(this) { derivedStateOf { firstVisibleItemIndex > 0 || firstVisibleItemScrollOffset > px } }.value
