package com.github.damontecres.wholphin.ui.playback

/**
 * Part of a video to play over and over
 */
data class RepeatSection(
    val startMs: Long,
    val endMs: Long,
) {
    /**
     * Move the start, pushing the end along if it gets in the way
     */
    fun moveStart(
        deltaMs: Long,
        durationMs: Long,
    ): RepeatSection {
        val newStart = (startMs + deltaMs).coerceIn(0, lastEnd(durationMs) - MIN_LENGTH_MS)
        return RepeatSection(newStart, endMs.coerceAtLeast(newStart + MIN_LENGTH_MS))
    }

    fun moveEnd(
        deltaMs: Long,
        durationMs: Long,
    ): RepeatSection = copy(endMs = (endMs + deltaMs).coerceIn(startMs + MIN_LENGTH_MS, lastEnd(durationMs)))

    companion object {
        const val MIN_LENGTH_MS = 1_000L
        const val MIN_DURATION_MS = 10_000L
        private const val DEFAULT_LENGTH_MS = 30_000L

        // Stop just short of the end of the video, so that it never counts as finished
        private const val END_MARGIN_MS = 1_000L

        private fun lastEnd(durationMs: Long) = durationMs - END_MARGIN_MS

        /**
         * A section starting from the given position. The video must be at least [MIN_DURATION_MS] long.
         */
        fun startingAt(
            positionMs: Long,
            durationMs: Long,
        ): RepeatSection =
            RepeatSection(0, 0)
                .moveStart(positionMs, durationMs)
                .let { RepeatSection(it.startMs, it.startMs).moveEnd(DEFAULT_LENGTH_MS, durationMs) }

        /**
         * How far one press moves a time, getting faster as the button is held
         */
        fun stepMs(repeatCount: Int): Long =
            when {
                repeatCount < 10 -> 1_000L
                repeatCount < 30 -> 5_000L
                repeatCount < 60 -> 15_000L
                else -> 60_000L
            }
    }
}
