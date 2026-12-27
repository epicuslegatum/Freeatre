package com.github.damontecres.wholphin.ui.ambience

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Paint
import android.graphics.PorterDuff
import android.graphics.PorterDuffColorFilter
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.drawIntoCanvas
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.platform.LocalResources
import com.github.damontecres.wholphin.R
import com.github.damontecres.wholphin.util.WholphinDispatchers
import kotlinx.coroutines.withContext
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.hypot
import kotlin.math.sin

/**
 * Coloured mist that swirls slowly behind everything.
 *
 * Working out real smoke is too slow for a TV, so this is a picture of fog on two sheets, which turn opposite ways
 * and are bent by slow waves.
 *
 * @param speed from 0 to 1
 * @param strength from 0 to 1. There's nothing to draw or move at 0.
 */
@Composable
fun Mist(
    strength: Float,
    speed: Float,
    colors: Pair<Color, Color>,
    ambience: Ambience,
    modifier: Modifier = Modifier,
) {
    val shown = animateFloatAsState(strength, tween(CHANGE_MS), label = "mist")
    val first = animateColorAsState(colors.first, tween(CHANGE_MS), label = "mist color")
    val second = animateColorAsState(colors.second, tween(CHANGE_MS), label = "mist color")
    LaunchedEffect(strength > 0f, speed) { ambience.pace = if (strength > 0f) speed * 2 else 0f }
    val resources = LocalResources.current
    val fog by produceState<Bitmap?>(null, strength > 0f) {
        if (strength > 0f && value == null) {
            value = withContext(WholphinDispatchers.IO) { BitmapFactory.decodeResource(resources, R.drawable.mist) }
        }
    }
    val sheets = remember { listOf(MistSheet(0), MistSheet(1)) }
    Spacer(
        modifier
            .fillMaxSize()
            .drawBehind {
                val image = fog ?: return@drawBehind
                if (shown.value <= 0f) return@drawBehind
                // Starts partway, where it's already bent
                val time = START + ambience.drift
                sheets[0].draw(this, image, time, first.value, shown.value)
                sheets[1].draw(this, image, time, second.value, shown.value)
            },
    )
}

private const val CHANGE_MS = 1800
private const val START = 40.0

private class MistSheet(
    private val index: Int,
) {
    private val points = FloatArray((CELLS + 1) * (CELLS + 1) * 2)
    private val paint = Paint(Paint.FILTER_BITMAP_FLAG or Paint.DITHER_FLAG or Paint.ANTI_ALIAS_FLAG)
    private var tint = 0

    fun draw(
        scope: DrawScope,
        image: Bitmap,
        time: Double,
        color: Color,
        strength: Float,
    ) {
        val (width, height) = scope.size
        bendMist(points, index, time, width, height)
        // The paint's own alpha is ignored for a mesh, so it has to be part of the color
        val wanted = color.copy(alpha = (strength * MOST_ALPHA).coerceIn(0f, 1f)).toArgb()
        if (wanted != tint) {
            tint = wanted
            paint.colorFilter = PorterDuffColorFilter(wanted, PorterDuff.Mode.SRC_IN)
        }
        scope.drawIntoCanvas {
            it.nativeCanvas.drawBitmapMesh(image, CELLS, CELLS, points, 0, null, 0, paint)
        }
    }

    companion object {
        private const val MOST_ALPHA = .6f
    }
}

internal const val CELLS = 18

/** Big enough to still cover the corners while turning and bent */
private const val COVER = 1.35

/**
 * Where each corner of the sheet's squares goes, as x and y in rows
 */
internal fun bendMist(
    points: FloatArray,
    index: Int,
    time: Double,
    width: Float,
    height: Float,
) {
    val side = hypot(width, height) * COVER
    val way = if (index == 0) 1 else -1
    val turn = way * time * .012 + index * 2.1
    val swirl = way * (.45 + .25 * sin(time * .05 + index))
    var i = 0
    for (row in 0..CELLS) {
        for (column in 0..CELLS) {
            val u = column.toDouble() / CELLS - .5
            val v = row.toDouble() / CELLS - .5
            val x = u + .022 * sin(2 * PI * v * 1.3 + time * .19 + index) + .012 * sin(2 * PI * (u * 2.1 + v * .7) - time * .13)
            val y = v + .022 * cos(2 * PI * u * 1.1 + time * .16 + index) + .012 * cos(2 * PI * (v * 1.9 - u * .6) + time * .11)
            // More in the middle, like stirring it
            val angle = turn + swirl * exp(-(x * x + y * y) * 14)
            points[i++] = (width / 2 + side * (x * cos(angle) - y * sin(angle))).toFloat()
            points[i++] = (height / 2 + side * (x * sin(angle) + y * cos(angle))).toFloat()
        }
    }
}
