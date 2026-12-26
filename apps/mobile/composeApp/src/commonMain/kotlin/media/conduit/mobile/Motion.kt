package media.conduit.mobile

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.EnterTransition
import androidx.compose.animation.ExitTransition
import androidx.compose.animation.ExperimentalSharedTransitionApi
import androidx.compose.animation.animateBounds
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.FiniteAnimationSpec
import androidx.compose.animation.core.snap
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.ReadOnlyComposable
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.LookaheadScope
import coil3.SingletonImageLoader
import coil3.compose.AsyncImage
import coil3.compose.AsyncImagePainter
import coil3.compose.LocalPlatformContext
import coil3.decode.DataSource
import coil3.request.ImageRequest
import coil3.request.crossfade
import media.conduit.mobile.foundation.LocalReducedMotion

/** How long anything on a screen takes to fade, so the whole app moves at one pace. */
internal const val FadeMillis = 220

/** How long a whole screen takes to replace another, with the bars that come and go with it. */
internal const val ScreenMillis = 350

/** Takes [millis], or no time at all when the viewer asks for reduced motion. */
@Composable
@ReadOnlyComposable
internal fun <T> fadeSpec(millis: Int = FadeMillis): FiniteAnimationSpec<T> =
    if (LocalReducedMotion.current) snap() else tween(millis)

/** Slides to its new place when the rows of [scope] change their order. Each row needs a `key` of its own. */
@OptIn(ExperimentalSharedTransitionApi::class)
@Composable
internal fun Modifier.slideInOrder(scope: LookaheadScope): Modifier {
    val spec = fadeSpec<Rect>()
    return animateBounds(scope, boundsTransform = { _, _ -> spec })
}

/** Bars that float over the screens. Ones that come or go with a screen of [screens] move along with it. */
@Composable
internal fun FadingChrome(
    visible: Boolean,
    modifier: Modifier = Modifier,
    millis: Int = ScreenMillis,
    screens: ScreenTransition<*>? = null,
    content: @Composable () -> Unit,
) {
    var shown by remember { mutableStateOf(visible) }
    val screen = screens?.current
    // The slide that this bar is a part of. The bar belongs to the lower screen, so it goes on Push and comes on Pop.
    val slide = remember(screen) {
        screens?.motion?.takeIf { shown != visible && it == if (visible) ScreenMotion.Pop else ScreenMotion.Push }
    }
    // Without this a bar stays for a frame after a tab without it has come.
    val cut = remember(screen) { shown && !visible && screens?.motion == ScreenMotion.None }
    SideEffect { shown = visible }
    val motion = screens?.motion ?: ScreenMotion.Fade
    AnimatedVisibility(
        visible,
        modifier,
        enter = when {
            motion == ScreenMotion.None || motion == slide -> EnterTransition.None
            else -> fadeIn(fadeSpec(millis))
        },
        exit = when (motion) {
            ScreenMotion.None -> ExitTransition.None
            // Stays until the upper screen has covered it.
            slide -> fadeOut(snap(delayMillis = millis))
            else -> fadeOut(fadeSpec(millis))
        },
    ) {
        if (screens == null) content() else Box(Modifier.drawWithContent {
            if (cut && !visible) return@drawWithContent
            if (slide == null || screen != screens.current) return@drawWithContent drawContent()
            val covered = if (slide == ScreenMotion.Push) screens.progress else 1f - screens.progress
            // A shadow may reach past the bar's own bounds.
            clipRect(left = -size.width, top = -size.height, right = size.width * (1f - covered), bottom = size.height * 2) {
                translate(left = -LowerScreenShift * covered * size.width) { this@drawWithContent.drawContent() }
            }
        }) { content() }
    }
}

/** Lets every picture fade in once it has loaded. One that is still in memory shows at once. */
@Composable
internal fun PicturesFadeIn() {
    val context = LocalPlatformContext.current
    val millis = if (LocalReducedMotion.current) 0 else FadeMillis
    // The new loader shares the caches of the last one. It has to be there before the first picture asks for it.
    remember(context, millis) {
        val loader = SingletonImageLoader.get(context)
        @OptIn(coil3.annotation.DelicateCoilApi::class)
        SingletonImageLoader.setUnsafe(loader.newBuilder().crossfade(millis).build())
    }
}

/**
 * Keeps the last picture until the next one has loaded, and then fades to it. Null means that the next one is
 * not known yet. Each [layer] has to cover the one below and reports when its picture is there.
 */
@Composable
internal fun <T : Any> PictureFade(
    picture: T?,
    modifier: Modifier = Modifier,
    layer: @Composable (picture: T, onLoaded: (AsyncImagePainter.State.Success) -> Unit) -> Unit,
) {
    val spec = fadeSpec<Float>()
    var shown by remember { mutableStateOf<T?>(null) }
    Box(modifier) {
        listOfNotNull(shown, picture).distinct().forEach { current ->
            key(current) {
                val alpha = remember { Animatable(0f) }
                var loaded by remember { mutableStateOf(false) }
                LaunchedEffect(loaded) {
                    if (!loaded || shown == current) return@LaunchedEffect
                    alpha.animateTo(1f, spec)
                    shown = current
                }
                Box(Modifier.fillMaxSize().graphicsLayer { this.alpha = if (shown == current) 1f else alpha.value }) {
                    layer(current) {
                        if (shown == null && it.result.dataSource == DataSource.MEMORY_CACHE) shown = current
                        loaded = true
                    }
                }
            }
        }
    }
}

/** A [PictureFade] of images that fill their space. */
@Composable
internal fun FadingArtwork(
    url: String?,
    contentDescription: String?,
    modifier: Modifier = Modifier,
    alignment: Alignment = Alignment.Center,
) {
    val context = LocalPlatformContext.current
    PictureFade(url, modifier) { current, onLoaded ->
        AsyncImage(
            model = remember(current, context) { ImageRequest.Builder(context).data(current).crossfade(false).build() },
            contentDescription = contentDescription,
            contentScale = ContentScale.Crop,
            alignment = alignment,
            onSuccess = onLoaded,
            modifier = Modifier.fillMaxSize(),
        )
    }
}
