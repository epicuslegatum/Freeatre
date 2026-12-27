package com.github.damontecres.wholphin.ui.ambience

import android.os.SystemClock
import androidx.compose.animation.core.withInfiniteAnimationFrameNanos
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableDoubleStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.graphics.Color
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.delay
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow

/**
 * Keeps time for things that move by themselves, such as the mist and the selected card's glow.
 *
 * They share this so that they're drawn together, at half the usual rate since they're slow, and so that nothing is
 * drawn at all while someone is moving around, which needs the time more, or has left the TV alone.
 */
@Stable
class Ambience(
    private val now: () -> Long = SystemClock::uptimeMillis,
) {
    /** How long it's been going, not counting when nothing needed it */
    var seconds by mutableDoubleStateOf(0.0)
        private set

    /** The same, but it slows to a stop instead of stopping at once */
    var drift by mutableDoubleStateOf(0.0)
        private set

    /** The colour of the selected card, once it's been selected for a moment */
    var tint by mutableStateOf<Color?>(null)

    /** How fast [drift] goes, which is 0 when there isn't any mist to move */
    @Volatile
    var pace = 0f

    private var breathing = 0
    private var speed = 0.0

    @Volatile
    private var touched = now()

    /** A button was pressed */
    fun touch() {
        touched = now()
    }

    /** Keep [seconds] going until cancelled */
    suspend fun breathe(): Nothing {
        breathing++
        try {
            awaitCancellation()
        } finally {
            breathing--
        }
    }

    suspend fun run(): Nothing {
        var last = 0L
        while (true) {
            if (!isNeeded()) {
                last = 0L
                delay(CHECK_MS)
                continue
            }
            // Skips every other frame
            delay(FRAME_MS)
            withInfiniteAnimationFrameNanos { frame ->
                // Not more, even if it was held up
                val passed = if (last == 0L) 0.0 else min((frame - last) / 1e9, .1)
                last = frame
                advance(passed)
            }
        }
    }

    private fun wantedSpeed(): Double = if (pace > 0f && now() - touched in SETTLE_MS..IDLE_MS) 1.0 else 0.0

    internal fun isNeeded(): Boolean = wantedSpeed() > 0 || (pace > 0f && speed > STILL) || (breathing > 0 && now() - touched < IDLE_MS)

    internal fun advance(passed: Double) {
        val wanted = wantedSpeed()
        val rate = if (wanted > speed) SPEED_UP else SLOW_DOWN
        speed += (wanted - speed) * (1 - exp(-passed * rate))
        if (wanted == 0.0 && speed <= STILL) speed = 0.0
        if (speed > 0) drift += passed * speed * pace
        if (breathing > 0) seconds += passed
    }

    companion object {
        private const val CHECK_MS = 150L
        private const val FRAME_MS = 20L

        /** After the last button press */
        private const val SETTLE_MS = 500L

        /** Stop moving, since nobody is looking */
        internal const val IDLE_MS = 5 * 60_000L
        private const val SPEED_UP = 1.5
        private const val SLOW_DOWN = 9.0
        private const val STILL = .01
    }
}

/** This one never moves, for previews and tests */
val LocalAmbience = staticCompositionLocalOf { Ambience() }

/** From 1 down to 1 - [depth] and back every few seconds */
internal fun breath(
    seconds: Double,
    depth: Float,
): Float = 1f - depth * ((1 - cos(seconds / BREATH_SECONDS * 2 * PI)) / 2).toFloat()

private const val BREATH_SECONDS = 4.5

/**
 * The same colour with this much light, as it looks to the eye, or as near as it can get. Nearly black has no
 * colour worth using, so that's [default].
 */
internal fun Color.lit(
    light: Float,
    default: Color,
): Color {
    fun linear(value: Float) = if (value <= .04045f) value / 12.92f else ((value + .055f) / 1.055f).pow(2.4f)

    fun screen(value: Float) = if (value <= .0031308f) value * 12.92f else 1.055f * value.pow(1 / 2.4f) - .055f

    val channels = listOf(linear(red), linear(green), linear(blue))
    val most = channels.max()
    if (most < .004f) return default
    val seen = .2126f * channels[0] + .7152f * channels[1] + .0722f * channels[2]
    val scale = min(light / max(seen, .0001f), 1 / most)
    // A strong blue can't be bright enough by itself, so add some white
    val white = max(0f, light - seen * scale)
    val (r, g, b) = channels.map { screen(min(1f, it * scale + white)).coerceIn(0f, 1f) }
    return Color(r, g, b)
}
