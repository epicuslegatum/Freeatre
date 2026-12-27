@file:OptIn(ExperimentalCoilApi::class)

package com.github.damontecres.wholphin.ui.nav

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.tween
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Canvas
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.CompositingStrategy
import androidx.compose.ui.graphics.FilterQuality
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.drawscope.CanvasDrawScope
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.toSize
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.tv.material3.MaterialTheme
import coil3.annotation.ExperimentalCoilApi
import coil3.compose.AsyncImage
import coil3.compose.useExistingImageAsPlaceholder
import coil3.request.ImageRequest
import coil3.request.transitionFactory
import com.github.damontecres.wholphin.preferences.BackdropStyle
import com.github.damontecres.wholphin.services.BackdropResult
import com.github.damontecres.wholphin.ui.CrossFadeFactory
import com.github.damontecres.wholphin.util.WholphinDispatchers
import kotlinx.coroutines.withContext
import kotlin.math.roundToInt
import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds

/**
 * Shows the current backdrop images provided by [com.github.damontecres.wholphin.services.BackdropService]
 */
@Composable
fun Backdrop(
    drawerIsOpen: Boolean,
    backdropStyle: BackdropStyle,
    viewModel: ApplicationContentViewModel = hiltViewModel(),
    modifier: Modifier = Modifier,
    enableTopScrim: Boolean = true,
    useExistingImageAsPlaceholder: Boolean = false,
    crossfadeDuration: Duration = 800.milliseconds,
    behindImage: @Composable () -> Unit = {},
) {
    val backdrop by viewModel.backdropService.backdropFlow.collectAsStateWithLifecycle()
    Backdrop(
        backdrop = backdrop,
        drawerIsOpen = drawerIsOpen,
        backdropStyle = backdropStyle,
        modifier = modifier,
        enableTopScrim = enableTopScrim,
        useExistingImageAsPlaceholder = useExistingImageAsPlaceholder,
        crossfadeDuration = crossfadeDuration,
        behindImage = behindImage,
    )
}

/**
 * Shows the current backdrop images provided by the [BackdropResult]
 */
@Composable
fun Backdrop(
    backdrop: BackdropResult,
    drawerIsOpen: Boolean,
    backdropStyle: BackdropStyle,
    modifier: Modifier = Modifier,
    enableTopScrim: Boolean = true,
    useExistingImageAsPlaceholder: Boolean = false,
    crossfadeDuration: Duration = 800.milliseconds,
    behindImage: @Composable () -> Unit = {},
) {
    val isRtl = LocalLayoutDirection.current == LayoutDirection.Rtl
    val baseBackgroundColor = MaterialTheme.colorScheme.background
    if (backdrop.hasColors &&
        (backdropStyle == BackdropStyle.BACKDROP_DYNAMIC_COLOR || backdropStyle == BackdropStyle.UNRECOGNIZED)
    ) {
        ColorWash(
            colors = WashColors(backdrop.primaryColor, backdrop.secondaryColor, backdrop.tertiaryColor, baseBackgroundColor, isRtl),
            modifier = modifier,
        )
    }
    behindImage()
    if (backdropStyle != BackdropStyle.BACKDROP_NONE) {
        Box(
            modifier = modifier.fillMaxSize(),
        ) {
            AsyncImage(
                model =
                    ImageRequest
                        .Builder(LocalContext.current)
                        .data(backdrop.imageUrl)
                        .useExistingImageAsPlaceholder(useExistingImageAsPlaceholder)
                        .transitionFactory(CrossFadeFactory(crossfadeDuration))
                        .build(),
                contentDescription = null,
                contentScale = ContentScale.Fit,
                alignment = Alignment.TopEnd,
                modifier =
                    Modifier
                        .align(Alignment.TopEnd)
                        .fillMaxHeight(.7f)
                        .fillMaxWidth(.7f)
                        .graphicsLayer(compositingStrategy = CompositingStrategy.Offscreen)
                        .drawWithContent {
                            val start = if (isRtl) size.width else 0f
                            drawContent()
                            if (drawerIsOpen) {
                                drawRect(
                                    brush = SolidColor(Color.Black),
                                    alpha = .75f,
                                )
                            }
                            // Subtle top scrim for system UI readability (clock, tabs)
                            if (enableTopScrim) {
                                drawRect(
                                    brush =
                                        Brush.verticalGradient(
                                            colorStops =
                                                arrayOf(
                                                    0f to Color.Black.copy(alpha = TOP_SCRIM_ALPHA),
                                                    TOP_SCRIM_END_FRACTION to Color.Transparent,
                                                ),
                                        ),
                                    blendMode = BlendMode.Multiply,
                                )
                            }
                            drawRect(
                                brush =
                                    Brush.horizontalGradient(
                                        colors = listOf(Color.Transparent, Color.Black),
                                        startX = start,
                                        endX = size.width * 0.6f,
                                    ),
                                blendMode = BlendMode.DstIn,
                            )
                            drawRect(
                                brush =
                                    Brush.verticalGradient(
                                        colors = listOf(Color.Black, Color.Transparent),
                                        startY = 0f,
                                        endY = size.height,
                                    ),
                                blendMode = BlendMode.DstIn,
                            )
                        },
            )
        }
    }
}

private data class WashColors(
    val primary: Color,
    val secondary: Color,
    val tertiary: Color,
    val background: Color,
    val isRtl: Boolean,
)

/** It's all soft gradients, so this looks the same when stretched to fill the screen */
private val washSize = IntSize(240, 135)

/**
 * Fills the screen with the colors of the backdrop. They're drawn once as a small picture, since
 * drawing the gradients at full size is too slow to animate.
 */
@Composable
private fun ColorWash(
    colors: WashColors,
    modifier: Modifier = Modifier,
) {
    var from by remember { mutableStateOf<ImageBitmap?>(null) }
    var to by remember { mutableStateOf<ImageBitmap?>(null) }
    val progress = remember { Animatable(1f) }
    LaunchedEffect(colors) {
        // Carry on from whatever is showing, which could be partway between two
        val lastFrom = from
        val lastTo = to
        val lastProgress = progress.value
        val (start, end) =
            withContext(WholphinDispatchers.Default) {
                val start =
                    if (lastTo == null || lastProgress >= 1f) {
                        lastTo
                    } else {
                        drawSmall {
                            lastFrom?.let { drawImage(it) }
                            drawImage(lastTo, alpha = lastProgress)
                        }
                    }
                start to drawSmall { drawWash(colors) }
            }
        progress.snapTo(if (start == null) 1f else 0f)
        from = start
        to = end
        progress.animateTo(1f, tween(1000))
    }
    Box(
        modifier =
            modifier
                .fillMaxSize()
                .drawBehind {
                    val fullSize = IntSize(size.width.roundToInt(), size.height.roundToInt())
                    val amount = progress.value
                    drawRect(colors.background)
                    if (amount < 1f) {
                        from?.let { drawImage(it, dstSize = fullSize, filterQuality = FilterQuality.Low) }
                    }
                    to?.let { drawImage(it, dstSize = fullSize, alpha = amount, filterQuality = FilterQuality.Low) }
                },
    )
}

private fun drawSmall(block: DrawScope.() -> Unit): ImageBitmap =
    ImageBitmap(washSize.width, washSize.height).also {
        CanvasDrawScope().draw(Density(1f), LayoutDirection.Ltr, Canvas(it), washSize.toSize(), block)
    }

private fun DrawScope.drawWash(colors: WashColors) {
    val start = if (colors.isRtl) size.width else 0f
    val end = if (colors.isRtl) 0f else size.width

    fun wash(
        color: Color,
        center: Offset,
    ) = drawRect(
        Brush.radialGradient(
            colors = listOf(color, Color.Transparent),
            center = center,
            radius = size.width * 0.8f,
        ),
    )

    drawRect(colors.background)
    // Top Left (Vibrant/Muted)
    wash(colors.secondary, Offset(start, 0f))
    // Bottom Right (DarkVibrant/DarkMuted)
    wash(colors.primary, Offset(end, size.height))
    // Bottom Left (Dark / Bridge)
    wash(colors.background, Offset(start, size.height))
    // Top Right (Under Image - Vibrant/Bright)
    wash(colors.tertiary, Offset(end, 0f))
}
