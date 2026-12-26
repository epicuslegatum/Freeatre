package com.github.damontecres.wholphin.data.model

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

/**
 * How film & TV cards look, which can be changed on the companion's page
 *
 * The names and defaults are the same as in the companion's look.py, which explains what each one is.
 * Lengths are for a 1920 pixel wide screen, and percentages are of the card's width unless they say otherwise.
 */
@Serializable
data class CardLook(
    val columns: Int = 8,
    val spacing: Int = 28,
    val height: Int = 166,
    val corners: Int = 4,
    val art: CardArt = CardArt.POSTER,
    val background: String = "#000000",
    /** Percentage of the card's height */
    val fadeStart: Int = 40,
    /** Percentage of the card's height */
    val fadeEnd: Int = 70,
    val border: String = "#8a7320",
    val borderSelected: String = "#e0bc34",
    val borderWidth: Int = 3,
    val glow: Int = 40,
    val cardGrow: Int = 8,
    val titleGrow: Int = 55,
    val speed: Int = 170,
    val titleSize: Int = 75,
    /** Percentage of the card's height */
    val titlePosition: Int = 75,
    val tagSize: Int = 9,
    val tagPosition: Int = 4,
    val tagSpacing: Int = 5,
    val missing: Int = 20,
) {
    /**
     * The companion checks these too, but a mistake there shouldn't be able to stop the app
     */
    fun coerced() =
        copy(
            columns = columns.coerceIn(3, 16),
            spacing = spacing.coerceIn(0, 100),
            height = height.coerceIn(100, 250),
            corners = corners.coerceIn(0, 50),
            fadeStart = fadeStart.coerceIn(0, 99),
            fadeEnd = fadeEnd.coerceIn(1, 100),
            borderWidth = borderWidth.coerceIn(0, 20),
            glow = glow.coerceIn(0, 100),
            cardGrow = cardGrow.coerceIn(0, 50),
            titleGrow = titleGrow.coerceIn(0, 200),
            speed = speed.coerceIn(0, 1000),
            titleSize = titleSize.coerceIn(10, 150),
            titlePosition = titlePosition.coerceIn(0, 100),
            tagSize = tagSize.coerceIn(2, 30),
            tagPosition = tagPosition.coerceIn(0, 50),
            tagSpacing = tagSpacing.coerceIn(0, 50),
            missing = missing.coerceIn(0, 100),
        )
}

@Serializable
enum class CardArt {
    /** These have the title on them already */
    @SerialName("poster")
    POSTER,

    /** Has the title floating above it */
    @SerialName("backdrop")
    BACKDROP,
}
