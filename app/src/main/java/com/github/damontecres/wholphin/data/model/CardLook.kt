package com.github.damontecres.wholphin.data.model

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import org.jellyfin.sdk.model.UUID
import org.jellyfin.sdk.model.serializer.UUIDSerializer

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
    /** The companion works this out, so that there's just enough space below the picture for the tags */
    val height: Int = 169,
    val corners: Int = 4,
    val picture: CardPictureType = CardPictureType.CLEAN,
    val gradient: CardGradientType = CardGradientType.PICTURE,
    /** For when [gradient] is the same for all, or there isn't a colour from the picture */
    val background: String = "#000000",
    /** Percentage of the card's height */
    val fadeStart: Int = 40,
    /** Percentage of the card's height, which the companion works out to be where the picture ends */
    val fadeEnd: Int = 88,
    val border: String = "#8a7320",
    val borderSelected: String = "#e0bc34",
    val borderWidth: Int = 3,
    val glow: Int = 40,
    val glowColour: CardGlowType = CardGlowType.PICTURE,
    /** How much of it goes away and comes back while a card stays selected */
    val glowPulse: Int = 50,
    val cardGrow: Int = 8,
    val titleGrow: Int = 55,
    val speed: Int = 170,
    val titleSize: Int = 75,
    /** Percentage of the card's height */
    val titlePosition: Int = 75,
    val titleShadow: Int = 85,
    val titleFade: Int = 65,
    val tagSize: Int = 9,
    val tagPosition: Int = 4,
    val tagSpacing: Int = 5,
    val missing: Int = 20,
    /** How strong the mist behind every page is */
    val mist: Int = 50,
    val mistSpeed: Int = 50,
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
            glowPulse = glowPulse.coerceIn(0, 100),
            cardGrow = cardGrow.coerceIn(0, 50),
            titleGrow = titleGrow.coerceIn(0, 200),
            speed = speed.coerceIn(0, 1000),
            titleSize = titleSize.coerceIn(10, 150),
            titlePosition = titlePosition.coerceIn(0, 100),
            titleShadow = titleShadow.coerceIn(0, 100),
            titleFade = titleFade.coerceIn(0, 100),
            tagSize = tagSize.coerceIn(2, 30),
            tagPosition = tagPosition.coerceIn(0, 50),
            tagSpacing = tagSpacing.coerceIn(0, 50),
            missing = missing.coerceIn(0, 100),
            mist = mist.coerceIn(0, 100),
            mistSpeed = mistSpeed.coerceIn(0, 100),
        )
}

@Serializable
enum class CardGradientType {
    /** A colour from each picture, which the companion finds */
    @SerialName("picture")
    PICTURE,

    @SerialName("same")
    SAME,
}

@Serializable
enum class CardGlowType {
    /** The same colour that the picture fades into, but brighter */
    @SerialName("picture")
    PICTURE,

    @SerialName("border")
    BORDER,
}

@Serializable
enum class CardPictureType {
    /** A poster without any text, with the title floating above it. Uses [POSTER] if there isn't one. */
    @SerialName("clean")
    CLEAN,

    /** Also has the title floating above it */
    @SerialName("backdrop")
    BACKDROP,

    /** These have the title on them already */
    @SerialName("poster")
    POSTER,
}

/**
 * The images that the companion has for cards, by item
 *
 * @param base goes before the name of a file
 * @param sized whether the companion can make them any size
 */
@Serializable
data class CardArtworks(
    val base: String = "",
    val items: Map<
        @Serializable(UUIDSerializer::class)
        UUID,
        CardArtwork,
    > = mapOf(),
    val sized: Boolean = false,
) {
    /**
     * @param width how many pixels wide it will be at its biggest
     */
    fun url(
        part: CardArtworkPart,
        width: Int,
    ): String? = part.file?.let { if (sized) "$base$it/${sizeStep(width)}" else base + it }

    companion object {
        private const val STEP = 16
        private const val MAX_WIDTH = 2560

        /** The next size up of those that the companion makes, see sizes.py */
        fun sizeStep(width: Int): Int = ((width + STEP - 1) / STEP * STEP).coerceIn(STEP, MAX_WIDTH)
    }
}

@Serializable
data class CardArtwork(
    @SerialName("p") val picture: CardArtworkPart? = null,
    @SerialName("t") val title: CardArtworkPart? = null,
    /** The names of those that someone chose, rather than being found automatically */
    @SerialName("c") val chosen: List<String> = listOf(),
    /** Colours for Jellyfin's own images, by their type */
    @SerialName("g") val colours: Map<String, String> = mapOf(),
) {
    val pictureChosen get() = picture != null && "p" in chosen
    val titleChosen get() = title != null && "t" in chosen
}

/**
 * @param use for titles without a file: words to write it, or none
 * @param x how far it's been moved, as a part of the card's width
 * @param colour for a picture to fade into
 */
@Serializable
data class CardArtworkPart(
    val file: String? = null,
    val ratio: Float = 1f,
    val use: String? = null,
    val x: Float = 0f,
    val y: Float = 0f,
    val zoom: Float = 1f,
    val colour: String? = null,
)
