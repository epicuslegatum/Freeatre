package com.github.damontecres.wholphin.ui.detail

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import androidx.tv.material3.MaterialTheme
import androidx.tv.material3.Text
import com.github.damontecres.wholphin.R
import com.github.damontecres.wholphin.data.model.WantedItem
import com.github.damontecres.wholphin.data.model.WantedStatus
import com.github.damontecres.wholphin.services.BackdropService
import com.github.damontecres.wholphin.services.NavigationManager
import com.github.damontecres.wholphin.ui.AppColors
import com.github.damontecres.wholphin.ui.components.TextButton
import com.github.damontecres.wholphin.ui.formatSeasonEpisode
import com.github.damontecres.wholphin.ui.launchIO
import com.github.damontecres.wholphin.ui.tryRequestFocus
import dagger.hilt.android.lifecycle.HiltViewModel
import java.time.format.DateTimeFormatter
import java.time.format.FormatStyle
import javax.inject.Inject

@HiltViewModel
class WantedViewModel
    @Inject
    constructor(
        private val navigationManager: NavigationManager,
        private val backdropService: BackdropService,
    ) : ViewModel() {
        fun showBackdrop(item: WantedItem) {
            viewModelScope.launchIO { backdropService.submit(item.toBaseItem()) }
        }

        fun close() = navigationManager.goBack()
    }

/**
 * Describes something that isn't in Jellyfin yet
 */
@Composable
fun WantedPage(
    item: WantedItem,
    modifier: Modifier = Modifier,
    viewModel: WantedViewModel = hiltViewModel(),
) {
    val focusRequester = remember { FocusRequester() }
    LaunchedEffect(item) {
        viewModel.showBackdrop(item)
        focusRequester.tryRequestFocus()
    }
    Box(
        contentAlignment = Alignment.CenterStart,
        modifier = modifier.fillMaxSize().padding(32.dp),
    ) {
        Column(
            verticalArrangement = Arrangement.spacedBy(8.dp),
            modifier =
                Modifier
                    .widthIn(max = 480.dp)
                    .background(AppColors.TransparentBlack50, shape = RoundedCornerShape(16.dp))
                    .padding(24.dp),
        ) {
            Text(
                text = item.show ?: item.title,
                style = MaterialTheme.typography.headlineMedium,
                color = MaterialTheme.colorScheme.onSurface,
            )
            val subtitle =
                if (item.show != null) {
                    listOfNotNull(formatSeasonEpisode(item.season, item.episode, padded = true), item.title).joinToString(" ")
                } else {
                    item.year?.toString()
                }
            subtitle?.let {
                Text(
                    text = it,
                    style = MaterialTheme.typography.titleMedium,
                    color = MaterialTheme.colorScheme.onSurface,
                )
            }
            Text(
                text = statusText(item),
                style = MaterialTheme.typography.titleMedium,
                color = MaterialTheme.colorScheme.primary,
            )
            item.overview?.let {
                Text(
                    text = it,
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurface,
                    maxLines = 8,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            TextButton(
                stringRes = R.string.wanted_close,
                onClick = viewModel::close,
                modifier = Modifier.padding(top = 8.dp).focusRequester(focusRequester),
            )
        }
    }
}

@Composable
private fun statusText(item: WantedItem): String {
    val resources = LocalResources.current
    return remember(item, resources) {
        val date = item.localDate?.let { DateTimeFormatter.ofLocalizedDate(FormatStyle.LONG).format(it) }
        when (item.status) {
            WantedStatus.DOWNLOADING -> {
                resources.getString(R.string.wanted_downloading_long)
            }

            WantedStatus.MISSING -> {
                if (date != null) {
                    resources.getString(R.string.wanted_missing_long, date)
                } else {
                    resources.getString(R.string.wanted_missing_undated)
                }
            }

            WantedStatus.UPCOMING -> {
                if (date != null) {
                    resources.getString(R.string.wanted_upcoming_long, date)
                } else {
                    resources.getString(R.string.wanted_unknown)
                }
            }

            WantedStatus.UNKNOWN -> {
                resources.getString(R.string.wanted_unknown)
            }
        }
    }
}
