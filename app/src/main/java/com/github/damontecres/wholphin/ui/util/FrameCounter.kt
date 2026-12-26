package com.github.damontecres.wholphin.ui.util

import android.os.Handler
import android.os.HandlerThread
import android.os.SystemClock
import android.view.FrameMetrics
import android.view.Window
import androidx.activity.compose.LocalActivity
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.tv.material3.Text
import com.github.damontecres.wholphin.R
import com.github.damontecres.wholphin.ui.AppColors
import kotlinx.coroutines.delay

/**
 * Measures how smoothly the app is drawing. It's turned on from the debug page until the app closes.
 */
object FrameCounter {
    var enabled by mutableStateOf(false)
}

/**
 * The frames drawn in the last few seconds
 *
 * @param lateMs frames that take longer than this are noticeable
 */
class FrameStats(
    private val lateMs: Float,
    private val windowMs: Long = 10_000,
) {
    data class Summary(
        val frames: Int,
        val latePercent: Int,
        val worstMs: Int,
    )

    private val frames = ArrayDeque<Pair<Long, Float>>()
    private var added = 0

    @Synchronized
    fun add(
        nowMs: Long,
        durationMs: Float,
    ) {
        frames.addLast(nowMs to durationMs)
        added++
        while (frames.first().first < nowMs - windowMs) frames.removeFirst()
    }

    /**
     * Null if nothing has moved since last time, other than from showing the last summary
     */
    @Synchronized
    fun summarize(): Summary? {
        val idle = added <= 2
        added = 0
        if (idle) return null
        return Summary(
            frames = frames.size,
            latePercent = frames.count { it.second > lateMs } * 100 / frames.size,
            worstMs = frames.maxOf { it.second }.toInt(),
        )
    }
}

@Composable
fun FrameCounterOverlay(modifier: Modifier = Modifier) {
    val window = LocalActivity.current?.window ?: return
    var summary by remember { mutableStateOf<FrameStats.Summary?>(null) }
    val stats =
        remember(window) {
            @Suppress("DEPRECATION")
            val refreshRate = window.windowManager.defaultDisplay.refreshRate
            // Being one frame behind is normal, since they're prepared in advance
            FrameStats(lateMs = 2 * 1000f / refreshRate)
        }
    DisposableEffect(window) {
        val thread = HandlerThread("FrameCounter").apply { start() }
        val listener =
            Window.OnFrameMetricsAvailableListener { _, metrics, _ ->
                stats.add(SystemClock.uptimeMillis(), metrics.getMetric(FrameMetrics.TOTAL_DURATION) / 1_000_000f)
            }
        window.addOnFrameMetricsAvailableListener(listener, Handler(thread.looper))
        onDispose {
            window.removeOnFrameMetricsAvailableListener(listener)
            thread.quitSafely()
        }
    }
    LaunchedEffect(stats) {
        while (true) {
            delay(1000)
            stats.summarize()?.let { summary = it }
        }
    }
    Text(
        text =
            summary?.let { stringResource(R.string.frame_counter, it.latePercent, it.worstMs, it.frames) }
                ?: stringResource(R.string.frame_counter_waiting),
        color = Color.White,
        fontSize = 11.sp,
        modifier =
            modifier
                .padding(8.dp)
                .background(AppColors.TransparentBlack75)
                .padding(horizontal = 6.dp, vertical = 2.dp),
    )
}
