package com.github.damontecres.wholphin.ui.cards

import android.content.res.Resources
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.tv.material3.MaterialTheme
import androidx.tv.material3.Text
import com.github.damontecres.wholphin.R
import com.github.damontecres.wholphin.data.model.WantedItem
import com.github.damontecres.wholphin.data.model.WantedStatus
import com.github.damontecres.wholphin.ui.AppColors
import java.time.LocalDate
import java.time.format.DateTimeFormatter

private const val IMAGE_ALPHA = .2f
private const val IMAGE_ALPHA_FOCUSED = .7f
private const val TEXT_ALPHA = .5f

/**
 * Makes the image of something that isn't in Jellyfin yet blend in with the page, until it's focused
 */
@Composable
fun Modifier.fadeWantedImage(
    wanted: Boolean,
    focused: Boolean,
): Modifier = if (wanted) fade(if (focused) IMAGE_ALPHA_FOCUSED else IMAGE_ALPHA) else this

/**
 * Same as [fadeWantedImage], but for text, which stays readable
 */
@Composable
fun Modifier.fadeWantedText(
    wanted: Boolean,
    focused: Boolean,
): Modifier = if (wanted) fade(if (focused) 1f else TEXT_ALPHA) else this

@Composable
private fun Modifier.fade(target: Float): Modifier {
    val alpha = animateFloatAsState(target, label = "wanted")
    return graphicsLayer { this.alpha = alpha.value }
}

/**
 * Says why something isn't in Jellyfin yet, or when it comes out
 */
@Composable
fun WantedTag(
    wanted: WantedItem,
    modifier: Modifier = Modifier,
) {
    val resources = LocalResources.current
    val text = remember(wanted, resources) { wanted.tagText(resources) }
    Text(
        text = text,
        style = MaterialTheme.typography.labelSmall,
        fontSize = 8.sp,
        lineHeight = 10.sp,
        maxLines = 1,
        softWrap = false,
        color = MaterialTheme.colorScheme.onSurface,
        modifier =
            modifier
                .padding(4.dp)
                .background(AppColors.TransparentBlack75, shape = RoundedCornerShape(25))
                .padding(horizontal = 3.dp, vertical = 1.dp),
    )
}

fun WantedItem.tagText(resources: Resources): String =
    when (status) {
        WantedStatus.DOWNLOADING -> resources.getString(R.string.wanted_downloading)
        WantedStatus.MISSING -> resources.getString(R.string.wanted_missing)
        WantedStatus.UNKNOWN -> resources.getString(R.string.wanted_no_date)
        WantedStatus.UPCOMING -> localDate?.let { shortDate(it) } ?: resources.getString(R.string.wanted_no_date)
    }

/**
 * Such as 3 Mar, or Mar 2028 if it's far enough away for the year to matter
 */
fun shortDate(
    date: LocalDate,
    today: LocalDate = LocalDate.now(),
): String = DateTimeFormatter.ofPattern(if (date < today.plusMonths(10)) "d MMM" else "MMM yyyy").format(date)
