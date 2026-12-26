package com.github.damontecres.wholphin.ui.cards

import android.content.res.Resources
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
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

/**
 * How visible the image is on cards for things that aren't in Jellyfin yet
 */
const val WANTED_ALPHA = .4f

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
        WantedStatus.UNKNOWN -> resources.getString(R.string.wanted_unknown)
        WantedStatus.UPCOMING -> localDate?.let { shortDate(it) } ?: resources.getString(R.string.wanted_unknown)
    }

/**
 * Such as 3 Mar, or Mar 2028 if it's far enough away for the year to matter
 */
fun shortDate(
    date: LocalDate,
    today: LocalDate = LocalDate.now(),
): String = DateTimeFormatter.ofPattern(if (date < today.plusMonths(10)) "d MMM" else "MMM yyyy").format(date)
