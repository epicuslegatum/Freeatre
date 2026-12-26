package com.github.damontecres.wholphin.ui.cards

import android.graphics.Bitmap
import android.util.LruCache
import androidx.compose.animation.core.LinearOutSlowInEasing
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsFocusedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.requiredSize
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.wrapContentWidth
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicText
import androidx.compose.foundation.text.TextAutoSize
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Check
import androidx.compose.runtime.Composable
import androidx.compose.runtime.State
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.graphics.CompositingStrategy
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.layout
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.res.colorResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.Font
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.util.lerp
import androidx.compose.ui.zIndex
import androidx.tv.material3.Border
import androidx.tv.material3.Card
import androidx.tv.material3.CardDefaults
import androidx.tv.material3.Glow
import androidx.tv.material3.Icon
import androidx.tv.material3.Text
import coil3.compose.AsyncImage
import coil3.request.ImageRequest
import coil3.request.allowHardware
import coil3.toBitmap
import com.github.damontecres.wholphin.R
import com.github.damontecres.wholphin.data.model.BaseItem
import com.github.damontecres.wholphin.data.model.CardArtwork
import com.github.damontecres.wholphin.data.model.CardArtworkPart
import com.github.damontecres.wholphin.data.model.CardArtworks
import com.github.damontecres.wholphin.data.model.CardLook
import com.github.damontecres.wholphin.data.model.CardPictureType
import com.github.damontecres.wholphin.ui.FontAwesome
import com.github.damontecres.wholphin.ui.LocalImageUrlService
import com.github.damontecres.wholphin.ui.util.LocalInterfaceCustomization
import org.jellyfin.sdk.model.api.ImageType
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sqrt

private val TitleFont = FontFamily(Font(R.font.league_gothic))

/** Pictures are this many times as tall as they're wide */
private const val PICTURE_HEIGHT = 1.5f

/** How visible something that's missing is when focused */
private const val LANDED_ALPHA = .7f
private const val MISSING_TEXT_ALPHA = .5f

/** Roughly the shape of a title written in [TitleFont] */
private const val WORDS_RATIO = 2.4f

/**
 * A film or show, with its title floating above the picture. Both grow when it's focused, the title more so.
 *
 * The companion's look.js does the same sums for its preview, so change both together.
 *
 * @param widthPx how wide it is, or 0 if that isn't known yet
 * @param edge which way to nudge the title so that it stays on the screen: 1 for the first column, -1 for the last, or else 0
 */
@Composable
fun PosterCard(
    item: BaseItem?,
    look: CardLook,
    widthPx: Int,
    onClick: () -> Unit,
    onLongClick: () -> Unit,
    modifier: Modifier = Modifier,
    edge: Int = 0,
    interactionSource: MutableInteractionSource = remember { MutableInteractionSource() },
) {
    val focused by interactionSource.collectIsFocusedAsState()
    // Only read while drawing, so that growing doesn't recompose or lay anything out
    val growth = animateFloatAsState(if (focused) 1f else 0f, tween(look.speed, easing = LinearOutSlowInEasing), label = "growth")
    val colors = remember(look) { LookColors(look) }
    val missing = item?.wanted != null

    val width = with(LocalDensity.current) { widthPx.toDp() }
    val height = width * look.height / 100

    Box(
        modifier =
            modifier
                // Above its neighbours, which the title can overlap
                .zIndex(if (focused) 1f else 0f)
                .fillMaxWidth()
                .aspectRatio(100f / look.height),
    ) {
        val imageUrlService = LocalImageUrlService.current
        val artworks = LocalCardArtworks.current
        val artwork = item?.let { artworks.items[it.id] }
        // Best first, for when some can't be loaded
        val pictures =
            remember(item, look.picture, widthPx, artwork, artworks.base) {
                if (item == null || widthPx <= 0) {
                    listOf()
                } else {
                    choosePictures(
                        type = look.picture,
                        artwork = artwork,
                        fileUrl = artworks::url,
                        jellyfinUrl = { imageUrlService.getItemImageUrl(item, it, widthPx, (widthPx * PICTURE_HEIGHT).toInt()) },
                    )
                }
            }
        var attempt by remember(pictures) { mutableIntStateOf(0) }
        val picture = pictures.getOrNull(attempt)
        val floating = item != null && widthPx > 0 && picture?.hasTitle != true
        val framed = remember(picture) { picture?.part?.let { framePicture(it) } }

        Box(
            modifier =
                Modifier
                    .fillMaxSize()
                    .graphicsLayer {
                        val scale = 1f + look.cardGrow / 100f * growth.value
                        scaleX = scale
                        scaleY = scale
                    }.drawBehind { glow(colors.borderSelected, look, growth.value) },
        ) {
            Card(
                onClick = onClick,
                onLongClick = onLongClick,
                interactionSource = interactionSource,
                shape = CardDefaults.shape(RoundedCornerShape(width * look.corners / 100)),
                scale = CardDefaults.scale(1f, 1f, 1f),
                border = CardDefaults.border(Border.None, Border.None, Border.None),
                glow = CardDefaults.glow(Glow.None, Glow.None, Glow.None),
                colors =
                    CardDefaults.colors(
                        containerColor = Color.Transparent,
                        focusedContainerColor = Color.Transparent,
                        pressedContainerColor = Color.Transparent,
                    ),
                modifier =
                    Modifier
                        .fillMaxSize()
                        .semantics { contentDescription = item?.name.orEmpty() },
            ) {
                Box(
                    modifier =
                        Modifier
                            .fillMaxSize()
                            .graphicsLayer {
                                if (missing) {
                                    val resting = look.missing / 100f
                                    alpha = lerp(resting, max(resting, LANDED_ALPHA), growth.value)
                                    compositingStrategy = CompositingStrategy.Offscreen
                                }
                            }.background(colors.background)
                            .drawWithCache {
                                val fade =
                                    Brush.verticalGradient(
                                        *look.fadeStops(floating, framed?.bottom ?: PICTURE_HEIGHT, colors.background),
                                    )
                                val stroke = look.borderWidth / 2f * density
                                val corner = CornerRadius(max(0f, size.width * look.corners / 100 - stroke / 2))
                                onDrawWithContent {
                                    drawContent()
                                    drawRect(fade)
                                    if (stroke > 0f) {
                                        drawRoundRect(
                                            color = lerp(colors.border, colors.borderSelected, growth.value),
                                            topLeft = Offset(stroke / 2, stroke / 2),
                                            size = Size(size.width - stroke, size.height - stroke),
                                            cornerRadius = corner,
                                            style = Stroke(stroke),
                                        )
                                    }
                                }
                            },
                ) {
                    if (picture != null) {
                        AsyncImage(
                            model = picture.url,
                            contentDescription = null,
                            contentScale = if (framed == null) ContentScale.Crop else ContentScale.FillBounds,
                            onError = { attempt++ },
                            modifier =
                                if (framed == null) {
                                    Modifier.fillMaxWidth().aspectRatio(1 / PICTURE_HEIGHT)
                                } else {
                                    Modifier.framed(framed)
                                },
                        )
                    }
                }
            }
            if (item != null) {
                CardTags(
                    item = item,
                    look = look,
                    width = width,
                    tick = colors.borderSelected,
                    modifier =
                        Modifier
                            // Focused cards raise themselves, which would hide these
                            .zIndex(2f)
                            .align(Alignment.BottomCenter)
                            .padding(bottom = width * look.tagPosition / 100)
                            .fadeMissing(missing, growth),
                )
            }
        }
        if (floating) {
            FloatingTitle(
                item = item,
                artwork = artwork,
                look = look,
                width = width,
                height = height,
                edge = edge,
                growth = growth,
                onDark = colors.background.luminance() < .2f,
            )
        }
    }
}

/**
 * The companion's images for cards. Items that aren't here use Jellyfin's.
 */
val LocalCardArtworks = compositionLocalOf { CardArtworks() }

/**
 * @param hasTitle whether it's printed on it
 * @param part how to frame it, or null to fill the space
 */
internal data class CardPicture(
    val url: String,
    val hasTitle: Boolean,
    val part: CardArtworkPart? = null,
)

internal fun choosePictures(
    type: CardPictureType,
    artwork: CardArtwork?,
    fileUrl: (CardArtworkPart) -> String?,
    jellyfinUrl: (ImageType) -> String?,
): List<CardPicture> =
    buildList {
        val part = artwork?.picture
        if (part != null && (artwork.pictureChosen || type == CardPictureType.CLEAN)) {
            fileUrl(part)?.let { add(CardPicture(it, false, part)) }
        }
        if (type == CardPictureType.BACKDROP) {
            jellyfinUrl(ImageType.BACKDROP)?.let { add(CardPicture(it, false)) }
        }
        jellyfinUrl(ImageType.PRIMARY)?.let { add(CardPicture(it, true)) }
    }

/**
 * Where a picture goes, as parts of the card's width
 */
internal data class FramedPicture(
    val width: Float,
    val height: Float,
    val left: Float,
    val top: Float,
) {
    val bottom get() = top + height
}

/**
 * Pictures cover the space above the fade, then move and zoom from there, but never leave a gap at the top or sides
 */
internal fun framePicture(part: CardArtworkPart): FramedPicture {
    val ratio = part.ratio.coerceIn(.05f, 50f)
    val cover = max(1f, PICTURE_HEIGHT * ratio)
    val least = max(1 / cover, LEAST_HEIGHT * ratio / cover)
    val width = cover * part.zoom.coerceIn(least, max(least, 10f))
    val height = width / ratio
    return FramedPicture(
        width = width,
        height = height,
        left = min(0f, max(1 - width, (1 - width) / 2 + part.x)),
        top = min(0f, max(LEAST_HEIGHT - height, (PICTURE_HEIGHT - height) / 2 + part.y)),
    )
}

/** Where a picture can end at the soonest */
private const val LEAST_HEIGHT = .9f

private fun Modifier.framed(picture: FramedPicture) =
    layout { measurable, constraints ->
        val card = constraints.maxWidth
        val placeable =
            measurable.measure(
                Constraints.fixed((card * picture.width).roundToInt(), (card * picture.height).roundToInt()),
            )
        layout(card, constraints.maxHeight) {
            placeable.place((card * picture.left).roundToInt(), (card * picture.top).roundToInt())
        }
    }

private class LookColors(
    look: CardLook,
) {
    val background = parse(look.background, Color.Black)
    val border = parse(look.border, Color.DarkGray)
    val borderSelected = parse(look.borderSelected, Color.White)

    private fun parse(
        text: String,
        default: Color,
    ): Color =
        text
            .removePrefix("#")
            .takeIf { it.length == 6 }
            ?.toLongOrNull(16)
            ?.let { Color(0xFF000000 or it) } ?: default
}

/**
 * Where the picture fades into the background. Posters have a title near the bottom, so they only fade at the very end.
 *
 * @param pictureBottom as a part of the card's width
 */
internal fun CardLook.fadeRange(
    floating: Boolean,
    pictureBottom: Float = PICTURE_HEIGHT,
): Pair<Float, Float> {
    val bottom = min(1f, pictureBottom * 100 / height)
    val end = if (floating) min(bottom, max(fadeEnd, fadeStart + 1) / 100f) else bottom
    val start = min(if (floating) fadeStart / 100f else bottom - .2f, end - .01f)
    return start.coerceAtLeast(0f) to end
}

private fun CardLook.fadeStops(
    floating: Boolean,
    pictureBottom: Float,
    color: Color,
): Array<Pair<Float, Color>> {
    val (start, end) = fadeRange(floating, pictureBottom)
    return arrayOf(start to color.copy(alpha = 0f), end to color)
}

/**
 * The width of a title as a part of the card's, so that wide and square ones look about as big as each other
 */
internal fun CardLook.titleWidth(ratio: Float): Float =
    min(1.04f, titleSize / 100f * sqrt(ratio / 2))
        .coerceAtMost(.36f * ratio)

/**
 * Real blurs need a newer Android than the Shield has, so this is a few outlines that get fainter
 */
private fun DrawScope.glow(
    color: Color,
    look: CardLook,
    growth: Float,
) {
    if (growth <= 0f || look.glow == 0) return
    val reach = size.width * .12f
    val step = reach / GLOW_STEPS
    val corner = size.width * look.corners / 100
    for (i in 0..<GLOW_STEPS) {
        val out = step * (i + .5f)
        val strength = 1f - (i + .5f) / GLOW_STEPS
        drawRoundRect(
            color = color,
            alpha = look.glow / 100f * .6f * strength * strength * growth,
            topLeft = Offset(-out, -out),
            size = Size(size.width + out * 2, size.height + out * 2),
            cornerRadius = CornerRadius(corner + out),
            style = Stroke(step),
        )
    }
}

private const val GLOW_STEPS = 10

private fun Modifier.fadeMissing(
    missing: Boolean,
    growth: State<Float>,
): Modifier = if (missing) graphicsLayer { alpha = lerp(MISSING_TEXT_ALPHA, 1f, growth.value) } else this

@Composable
private fun FloatingTitle(
    item: BaseItem,
    artwork: CardArtwork?,
    look: CardLook,
    width: Dp,
    height: Dp,
    edge: Int,
    growth: State<Float>,
    onDark: Boolean,
) {
    val chosen = artwork?.title?.takeIf { artwork.titleChosen }
    if (chosen?.use == "none") return

    val context = LocalContext.current
    val artworks = LocalCardArtworks.current
    val imageUrlService = LocalImageUrlService.current
    val pixels = with(LocalDensity.current) { width.roundToPx() }
    // Best first, for when some can't be loaded. It's written if they all can't.
    val urls =
        remember(item, artwork?.title, chosen, artworks.base, pixels, look.titleGrow) {
            buildList {
                if (chosen?.use == "words") return@buildList
                chosen?.let(artworks::url)?.let { add(it) }
                if (item.wanted != null || ImageType.LOGO in item.data.imageTags.orEmpty()) {
                    // As big as it gets, so that it stays sharp
                    imageUrlService
                        .getItemImageUrl(item, ImageType.LOGO, fillWidth = (pixels * (1.04f + look.titleGrow / 100f)).toInt())
                        ?.let { add(it) }
                }
                if (chosen == null) artwork?.title?.let(artworks::url)?.let { add(it) }
            }
        }
    var attempt by remember(urls) { mutableIntStateOf(0) }
    val url = urls.getOrNull(attempt)
    var details by remember(url) { mutableStateOf(url?.let { titleDetails.get(it) }) }
    val ratio = if (url == null) WORDS_RATIO else details?.ratio ?: 2f

    val titleWidth = width * look.titleWidth(ratio) * (chosen?.zoom?.coerceIn(.1f, 5f) ?: 1f)
    val titleHeight = titleWidth / ratio
    val aside = width * (chosen?.x?.coerceIn(-2f, 2f) ?: 0f)
    val middle = height * look.titlePosition / 100 + width * (chosen?.y?.coerceIn(-2f, 2f) ?: 0f)
    val scale = 1f + look.titleGrow / 100f
    // Keep it on the screen at either end
    val over = ((titleWidth * scale - width * (1f + look.cardGrow / 100f)) / 2).coerceAtLeast(0.dp)
    // Follow the card as it grows from its own middle
    val across = over * edge + aside * (look.cardGrow / 100f)
    val down = (middle - height / 2) * (look.cardGrow / 100f)

    Box(
        contentAlignment = Alignment.Center,
        modifier =
            Modifier
                .offset(x = aside, y = middle - titleHeight / 2)
                // Centred on the card, even if it's wider
                .fillMaxWidth()
                .wrapContentWidth(Alignment.CenterHorizontally, unbounded = true)
                .graphicsLayer {
                    val now = 1f + (scale - 1f) * growth.value
                    scaleX = now
                    scaleY = now
                    translationX = across.toPx() * growth.value
                    translationY = down.toPx() * growth.value
                    // Here rather than with fadeMissing, which would cut off what's outside the card
                    if (item.wanted != null) alpha = lerp(MISSING_TEXT_ALPHA, 1f, growth.value)
                    // Letters can reach a little outside
                    compositingStrategy = CompositingStrategy.ModulateAlpha
                }.requiredSize(titleWidth, titleHeight),
    ) {
        if (url == null) {
            BasicText(
                text = item.title.orEmpty().uppercase(),
                style =
                    TextStyle(
                        color = if (onDark) Color.White else Color.Black,
                        fontFamily = TitleFont,
                        textAlign = TextAlign.Center,
                    ),
                overflow = TextOverflow.Ellipsis,
                autoSize =
                    TextAutoSize.StepBased(
                        minFontSize = 5.sp,
                        maxFontSize = with(LocalDensity.current) { (titleHeight * .68f).toSp() }.takeIf { it > 5.sp } ?: 6.sp,
                        stepSize = 1.sp,
                    ),
                modifier = Modifier.fillMaxWidth(),
            )
        } else {
            AsyncImage(
                model =
                    remember(url) {
                        ImageRequest
                            .Builder(context)
                            .data(url)
                            // So that its colours can be looked at
                            .allowHardware(false)
                            .build()
                    },
                contentDescription = null,
                contentScale = ContentScale.Fit,
                colorFilter = if (onDark && details?.dark == true) ColorFilter.tint(Color.White) else null,
                onSuccess = {
                    if (details == null) {
                        val image = it.result.image
                        details =
                            TitleDetails(
                                ratio = if (image.height > 0) image.width.toFloat() / image.height else 2f,
                                dark = isDark(image.toBitmap()),
                            ).also { found -> titleDetails.put(url, found) }
                    }
                },
                onError = { attempt++ },
                modifier = Modifier.fillMaxSize(),
            )
        }
    }
}

private data class TitleDetails(
    val ratio: Float,
    val dark: Boolean,
)

private val titleDetails = LruCache<String, TitleDetails>(1000)

/**
 * Whether nearly all of an image would disappear on black
 */
internal fun isDark(bitmap: Bitmap): Boolean {
    var seen = 0
    var dark = 0
    for (y in 0..<SAMPLES) {
        for (x in 0..<SAMPLES) {
            val color = Color(bitmap.getPixel((x * 2 + 1) * bitmap.width / (SAMPLES * 2), (y * 2 + 1) * bitmap.height / (SAMPLES * 2)))
            if (color.alpha > .5f) {
                seen++
                if (color.luminance() < .03f) dark++
            }
        }
    }
    return seen > 0 && dark > seen * .85f
}

private const val SAMPLES = 24

@Composable
private fun CardTags(
    item: BaseItem,
    look: CardLook,
    width: Dp,
    tick: Color,
    modifier: Modifier,
) {
    val size = width * look.tagSize / 100
    val style =
        with(LocalDensity.current) {
            TextStyle(fontSize = size.toSp(), lineHeight = (size * 1.2f).toSp(), fontWeight = FontWeight.Medium)
        }
    val color = Color(0xFFE6E0E9)
    Row(
        horizontalArrangement = Arrangement.spacedBy(width * look.tagSpacing / 100, Alignment.CenterHorizontally),
        verticalAlignment = Alignment.CenterVertically,
        modifier = modifier.fillMaxWidth(),
    ) {
        if (item.wanted != null) {
            val resources = LocalResources.current
            Text(
                text = remember(item.wanted, resources) { item.wanted.tagText(resources) },
                style = style,
                color = color,
                maxLines = 1,
                softWrap = false,
            )
        } else {
            ItemTags(item, style, color, tick, size)
        }
    }
}

@Composable
private fun ItemTags(
    item: BaseItem,
    style: TextStyle,
    color: Color,
    tick: Color,
    size: Dp,
) {
    val customization = LocalInterfaceCustomization.current
    val data = item.data.userData
    val type = ItemCardImageType.from(item.type)
    item.data.productionYear?.let {
        Text(text = it.toString(), style = style, color = color, maxLines = 1, softWrap = false)
    }
    val percent = data?.playedPercentage?.takeIf { it > 0 && it < 100 }
    val left = data?.unplayedItemCount ?: 0
    if (percent != null && type in customization.watchProgress) {
        Progress((percent / 100).toFloat(), tick, size)
    } else if (data?.played == true && type in customization.watchedIndicator) {
        Icon(
            imageVector = Icons.Default.Check,
            contentDescription = null,
            tint = tick,
            modifier = Modifier.size(size * 1.2f),
        )
    } else if (left > 0 && customization.unwatchedCount) {
        Text(
            text = left.toString(),
            style = style,
            color = color,
            maxLines = 1,
            softWrap = false,
            modifier =
                Modifier
                    .background(Color.White.copy(alpha = .18f), RoundedCornerShape(30))
                    .padding(horizontal = size * .4f),
        )
    }
    if (data?.isFavorite == true && customization.favoriteIndicator) {
        Text(
            text = stringResource(R.string.fa_heart),
            style = style.copy(fontFamily = FontAwesome, fontSize = style.fontSize * .85f),
            color = colorResource(android.R.color.holo_red_light),
            maxLines = 1,
        )
    }
    val versions = item.data.mediaSourceCount ?: 0
    if (versions > 1 && customization.versionsIndicator) {
        Text(text = "×$versions", style = style, color = color, maxLines = 1, softWrap = false)
    }
}

@Composable
private fun Progress(
    amount: Float,
    color: Color,
    size: Dp,
) = Box(
    Modifier
        .size(width = size * 3, height = size * .35f)
        .background(Color.White.copy(alpha = .25f), RoundedCornerShape(50))
        .drawBehind {
            drawRoundRect(color, size = Size(this.size.width * amount, this.size.height), cornerRadius = CornerRadius(this.size.height / 2))
        },
)
