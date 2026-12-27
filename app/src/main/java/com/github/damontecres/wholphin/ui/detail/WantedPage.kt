package com.github.damontecres.wholphin.ui.detail

import android.content.Context
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import androidx.tv.material3.MaterialTheme
import androidx.tv.material3.Text
import com.github.damontecres.wholphin.R
import com.github.damontecres.wholphin.data.model.GrabState
import com.github.damontecres.wholphin.data.model.GrabStatus
import com.github.damontecres.wholphin.data.model.WantedItem
import com.github.damontecres.wholphin.data.model.WantedKind
import com.github.damontecres.wholphin.data.model.WantedStatus
import com.github.damontecres.wholphin.services.BackdropService
import com.github.damontecres.wholphin.services.CompanionService
import com.github.damontecres.wholphin.services.NavigationManager
import com.github.damontecres.wholphin.ui.AppColors
import com.github.damontecres.wholphin.ui.components.ExpandableFaButton
import com.github.damontecres.wholphin.ui.components.describe
import com.github.damontecres.wholphin.ui.formatSeasonEpisode
import com.github.damontecres.wholphin.ui.launchIO
import com.github.damontecres.wholphin.ui.showToast
import com.github.damontecres.wholphin.ui.tryRequestFocus
import dagger.hilt.android.lifecycle.HiltViewModel
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import java.time.format.DateTimeFormatter
import java.time.format.FormatStyle
import javax.inject.Inject
import kotlin.time.Duration.Companion.seconds

@HiltViewModel
class WantedViewModel
    @Inject
    constructor(
        @param:ApplicationContext private val context: Context,
        private val navigationManager: NavigationManager,
        private val backdropService: BackdropService,
        private val companionService: CompanionService,
    ) : ViewModel() {
        private val _state = MutableStateFlow(WantedState())
        val state: StateFlow<WantedState> = _state.asStateFlow()

        private var asking: Job? = null

        /**
         * Keep up with how it's going until cancelled
         */
        suspend fun follow(item: WantedItem) {
            var misses = 0
            while (true) {
                val source = state.value.source ?: item.source ?: return
                val status = companionService.getGrabStatus(source)
                // Unless something else was asked for in the meantime
                if (source == (state.value.source ?: item.source) && asking?.isActive != true) {
                    if (status != null) {
                        misses = 0
                        update(status)
                        if (!status.state.busy) return
                    } else if (++misses >= MOST_MISSES) {
                        return
                    }
                }
                delay(3.seconds)
            }
        }

        private fun update(status: GrabStatus) {
            if (status.state != state.value.status?.state) companionService.forgetWanted()
            _state.update { it.copy(status = status) }
        }

        fun grab(source: String) {
            // Pressing it again while waiting does nothing
            if (asking?.isActive == true) return
            asking =
                viewModelScope
                    .launchIO {
                        _state.update { it.copy(source = source, status = GrabStatus(true, GrabState.SEARCHING)) }
                        val (status, error) = companionService.grab(source)
                        if (error != null) showToast(context, error.describe(context))
                        update(status ?: GrabStatus(true, GrabState.IDLE))
                    }.also { job -> job.invokeOnCompletion { _state.update { it.copy(asked = it.asked + 1) } } }
        }

        fun showBackdrop(item: WantedItem) {
            viewModelScope.launchIO { backdropService.submit(item.toBaseItem()) }
        }

        fun close() = navigationManager.goBack()
    }

/**
 * @param source what was asked for, or null if it's just the item itself
 * @param asked goes up each time, to start following it again
 */
data class WantedState(
    val source: String? = null,
    val status: GrabStatus? = null,
    val asked: Int = 0,
)

private const val MOST_MISSES = 5

/**
 * Describes something that isn't in Jellyfin yet, and downloads it
 */
@Composable
fun WantedPage(
    item: WantedItem,
    modifier: Modifier = Modifier,
    viewModel: WantedViewModel = hiltViewModel(),
) {
    val state by viewModel.state.collectAsState()
    LaunchedEffect(item) { viewModel.showBackdrop(item) }
    LaunchedEffect(item, state.asked) { viewModel.follow(item) }
    WantedContent(
        item = item,
        status = state.status,
        wholeSeason = state.source != null && state.source == item.seasonSource,
        onGrab = viewModel::grab,
        onClose = viewModel::close,
        modifier = modifier,
    )
}

/**
 * @param wholeSeason whether [status] is about the season instead of this episode
 */
@Composable
fun WantedContent(
    item: WantedItem,
    status: GrabStatus?,
    wholeSeason: Boolean,
    onGrab: (String) -> Unit,
    onClose: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val closeFocus = remember { FocusRequester() }
    val grabFocus = remember { FocusRequester() }
    // It gets downloaded by itself when it comes out, and there won't be anything to find before then
    val canGrab = item.source != null && status?.allowed == true && status.state.canAsk && item.status != WantedStatus.UPCOMING
    LaunchedEffect(canGrab) { (if (canGrab) grabFocus else closeFocus).tryRequestFocus() }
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
                text = statusText(item, status.takeIf { !wholeSeason }),
                style = MaterialTheme.typography.titleMedium,
                color = MaterialTheme.colorScheme.primary,
            )
            grabText(item, status, wholeSeason)?.let {
                Text(
                    text = it,
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurface,
                )
            }
            if (status?.state == GrabState.DOWNLOADING && status.percent != null) {
                GrabProgress(status.percent)
            }
            item.overview?.let {
                Text(
                    text = it,
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurface,
                    maxLines = 8,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            Row(
                horizontalArrangement = Arrangement.spacedBy(16.dp),
                modifier = Modifier.padding(top = 8.dp),
            ) {
                if (canGrab) {
                    ExpandableFaButton(
                        title =
                            when (item.kind) {
                                WantedKind.EPISODE -> R.string.grab_episode
                                WantedKind.SEASON -> R.string.grab_season
                                WantedKind.SHOW -> R.string.grab_show
                                WantedKind.FILM -> R.string.grab_film
                            },
                        iconStringRes = R.string.fa_download,
                        onClick = { item.source?.let(onGrab) },
                        modifier = Modifier.focusRequester(grabFocus),
                    )
                    item.seasonSource?.let { source ->
                        ExpandableFaButton(
                            title = R.string.grab_season,
                            iconStringRes = R.string.fa_layer_group,
                            onClick = { onGrab(source) },
                        )
                    }
                }
                ExpandableFaButton(
                    title = R.string.wanted_close,
                    iconStringRes = R.string.fa_xmark,
                    onClick = onClose,
                    modifier = Modifier.focusRequester(closeFocus),
                )
            }
        }
    }
}

@Composable
private fun GrabProgress(percent: Int) {
    val amount by animateFloatAsState(percent / 100f, label = "progress")
    val color = MaterialTheme.colorScheme.primary
    Box(
        Modifier
            .fillMaxWidth()
            .height(4.dp)
            .background(MaterialTheme.colorScheme.onSurface.copy(alpha = .2f), RoundedCornerShape(50))
            .drawBehind {
                drawRoundRect(color, size = Size(size.width * amount, size.height), cornerRadius = CornerRadius(size.height / 2))
            },
    )
}

/**
 * What's happening after asking for it, or null if there's nothing to add to [statusText]
 */
@Composable
private fun grabText(
    item: WantedItem,
    status: GrabStatus?,
    wholeSeason: Boolean,
): String? {
    val app = stringResource(if (item.kind == WantedKind.FILM) R.string.radarr else R.string.sonarr)
    val text =
        when (status?.state) {
            null, GrabState.IDLE -> {
                return if (item.status == WantedStatus.UPCOMING && status?.allowed == true) {
                    stringResource(R.string.grab_upcoming, app)
                } else {
                    null
                }
            }

            GrabState.SEARCHING -> {
                stringResource(R.string.grab_searching)
            }

            GrabState.STARTING -> {
                stringResource(R.string.grab_starting)
            }

            GrabState.DOWNLOADING -> {
                val time =
                    status.minutes?.let {
                        if (it < 60) {
                            pluralStringResource(R.plurals.grab_minutes, it, it)
                        } else {
                            pluralStringResource(R.plurals.grab_hours, (it + 30) / 60, (it + 30) / 60)
                        }
                    }
                listOfNotNull(status.percent?.let { "$it%" }, time).joinToString(", ").ifEmpty { return null }
            }

            GrabState.IMPORTING -> {
                stringResource(R.string.grab_importing)
            }

            GrabState.STUCK -> {
                stringResource(R.string.grab_stuck, app)
            }

            GrabState.NOTHING -> {
                stringResource(R.string.grab_nothing, app)
            }

            GrabState.FAILED -> {
                stringResource(R.string.grab_failed, app)
            }

            GrabState.DONE -> {
                stringResource(R.string.grab_done)
            }
        }
    return if (wholeSeason) stringResource(R.string.grab_about_season, item.season ?: 0, text) else text
}

@Composable
private fun statusText(
    item: WantedItem,
    status: GrabStatus?,
): String {
    val resources = LocalResources.current
    // Newer than when the list was made
    val downloading = status?.state == GrabState.DOWNLOADING
    return remember(item, downloading, resources) {
        if (downloading) return@remember resources.getString(R.string.wanted_downloading_long)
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
