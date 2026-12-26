package com.github.damontecres.wholphin.ui.detail

import android.content.Context
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowForward
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.LifecycleEventEffect
import androidx.lifecycle.viewModelScope
import androidx.tv.material3.MaterialTheme
import androidx.tv.material3.Text
import com.github.damontecres.wholphin.R
import com.github.damontecres.wholphin.data.model.BaseItem
import com.github.damontecres.wholphin.services.HiddenPin
import com.github.damontecres.wholphin.services.HiddenService
import com.github.damontecres.wholphin.services.NavigationManager
import com.github.damontecres.wholphin.services.UnlockResult
import com.github.damontecres.wholphin.ui.cards.GridCard
import com.github.damontecres.wholphin.ui.components.BasicDialog
import com.github.damontecres.wholphin.ui.components.DialogItem
import com.github.damontecres.wholphin.ui.components.DialogPopup
import com.github.damontecres.wholphin.ui.components.GridTitle
import com.github.damontecres.wholphin.ui.components.LoadingPage
import com.github.damontecres.wholphin.ui.components.PinPrompt
import com.github.damontecres.wholphin.ui.components.ViewOptions
import com.github.damontecres.wholphin.ui.components.describe
import com.github.damontecres.wholphin.ui.launchDefault
import com.github.damontecres.wholphin.ui.preferences.SetPinFlow
import com.github.damontecres.wholphin.ui.showToast
import com.github.damontecres.wholphin.ui.tryRequestFocus
import dagger.hilt.android.lifecycle.HiltViewModel
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import org.jellyfin.sdk.api.client.ApiClient
import org.jellyfin.sdk.api.client.exception.ApiClientException
import org.jellyfin.sdk.api.client.extensions.libraryApi
import timber.log.Timber
import java.util.UUID
import javax.inject.Inject

data class HiddenPageState(
    /** Null until the right PIN is entered */
    val items: List<HiddenItem>? = null,
    val loading: Boolean = false,
    /** Goes up each time that the PIN was wrong */
    val attempt: Int = 0,
)

data class HiddenItem(
    val item: BaseItem,
    val everyone: Boolean,
)

@HiltViewModel
class HiddenViewModel
    @Inject
    constructor(
        @param:ApplicationContext private val context: Context,
        private val api: ApiClient,
        private val hiddenService: HiddenService,
        private val navigationManager: NavigationManager,
    ) : ViewModel() {
        private val _state = MutableStateFlow(HiddenPageState())
        val state: StateFlow<HiddenPageState> = _state.asStateFlow()
        val pin: StateFlow<HiddenPin> = hiddenService.pin

        private var enteredPin = ""
        private var job: Job? = null

        fun unlock(pin: String) {
            if (job?.isActive == true) return
            _state.update { it.copy(loading = true) }
            job =
                viewModelScope.launchDefault {
                    when (val result = hiddenService.unlock(pin)) {
                        is UnlockResult.Failure -> {
                            showToast(context, result.error.describe(context))
                            _state.update { it.copy(loading = false, attempt = it.attempt + 1) }
                        }

                        is UnlockResult.Success -> {
                            enteredPin = pin
                            val items = getItems(result.items)
                            _state.update { it.copy(items = items, loading = false) }
                        }
                    }
                }
        }

        /**
         * One at a time, since lists leave hidden items out
         */
        private suspend fun getItems(found: List<Pair<UUID, Boolean>>): List<HiddenItem> =
            coroutineScope {
                val semaphore = Semaphore(6)
                found
                    .map { (id, everyone) ->
                        async {
                            semaphore.withPermit {
                                try {
                                    HiddenItem(BaseItem(api.libraryApi.getItem(id).content, false), everyone)
                                } catch (ex: ApiClientException) {
                                    Timber.w(ex, "Could not get hidden item %s", id)
                                    null
                                }
                            }
                        }
                    }.awaitAll()
                    .filterNotNull()
            }

        fun createPin(pin: String) {
            if (job?.isActive == true) return
            job =
                viewModelScope.launchDefault {
                    val error = hiddenService.createPin(pin)
                    if (error != null) showToast(context, error.describe(context))
                }
        }

        fun showAgain(hidden: HiddenItem) {
            if (job?.isActive == true) return
            job =
                viewModelScope.launchDefault {
                    val error = hiddenService.show(hidden.item.id, enteredPin)
                    if (error != null) {
                        showToast(context, error.describe(context))
                    } else {
                        _state.update { it.copy(items = it.items?.filterNot { other -> other.item.id == hidden.item.id }) }
                    }
                }
        }

        fun lock() {
            job?.cancel()
            enteredPin = ""
            _state.value = HiddenPageState()
        }

        fun open(item: BaseItem) = navigationManager.navigateTo(item.destination())

        fun goBack() = navigationManager.goBack()
    }

/**
 * Everything the user has hidden, to open or show again
 */
@Composable
fun HiddenPage(
    modifier: Modifier = Modifier,
    viewModel: HiddenViewModel = hiltViewModel(),
) {
    val state by viewModel.state.collectAsState()
    val pin by viewModel.pin.collectAsState()
    // Someone else might be the next to pick up the remote
    LifecycleEventEffect(Lifecycle.Event.ON_STOP) { viewModel.lock() }

    val items = state.items
    when {
        state.loading -> {
            LoadingPage(modifier)
        }

        items != null -> {
            HiddenGrid(
                items = items,
                onOpen = viewModel::open,
                onShowAgain = viewModel::showAgain,
                modifier = modifier,
            )
        }

        pin == HiddenPin.CAN_CREATE -> {
            SetPinFlow(
                currentPin = null,
                onAddPin = viewModel::createPin,
                onRemovePin = {},
                onDismissRequest = viewModel::goBack,
                title = R.string.hide_create_pin,
            )
        }

        pin == HiddenPin.MISSING -> {
            HiddenMessage(stringResource(R.string.hide_no_pin), modifier)
        }

        else -> {
            // Pressing left would open the menu if this wasn't a dialog
            BasicDialog(onDismissRequest = viewModel::goBack) {
                PinPrompt(attempt = state.attempt, onConfirm = viewModel::unlock, modifier = Modifier.padding(16.dp))
            }
        }
    }
}

@Composable
fun HiddenGrid(
    items: List<HiddenItem>,
    onOpen: (BaseItem) -> Unit,
    onShowAgain: (HiddenItem) -> Unit,
    modifier: Modifier = Modifier,
) {
    if (items.isEmpty()) {
        HiddenMessage(stringResource(R.string.hidden_empty), modifier)
        return
    }
    var chosen by remember { mutableStateOf<HiddenItem?>(null) }
    val focusRequester = remember { FocusRequester() }
    LaunchedEffect(Unit) { focusRequester.tryRequestFocus() }
    val viewOptions = remember { ViewOptions() }
    Column(modifier = modifier) {
        GridTitle(stringResource(R.string.hidden_title))
        CardGrid(
            pager = items.map { it.item },
            onClickItem = { index: Int, _: BaseItem -> chosen = items.getOrNull(index) },
            onLongClickItem = { index: Int, _: BaseItem -> chosen = items.getOrNull(index) },
            onClickPlay = { _, item -> onOpen(item) },
            letterPosition = { _: Char -> 0 },
            gridFocusRequester = focusRequester,
            showJumpButtons = false,
            showLetterButtons = false,
            initialPosition = 0,
            spacing = viewOptions.spacing.dp,
            cardContent = @Composable { (item, _, onClick, onLongClick, widthPx, mod) ->
                GridCard(
                    item = item,
                    onClick = onClick,
                    onLongClick = onLongClick,
                    fillWidth = widthPx,
                    modifier = mod,
                    imageAspectRatio = viewOptions.aspectRatio.ratio,
                )
            },
            columns = COLUMNS,
            modifier = Modifier.fillMaxSize(),
        )
    }
    chosen?.let { hidden ->
        DialogPopup(
            showDialog = true,
            title = hidden.item.title.orEmpty(),
            dialogItems =
                listOf(
                    DialogItem(stringResource(R.string.go_to), Icons.AutoMirrored.Filled.ArrowForward) { onOpen(hidden.item) },
                    DialogItem(
                        stringResource(if (hidden.everyone) R.string.hidden_show_again_everyone else R.string.hidden_show_again),
                        R.string.fa_eye,
                    ) { onShowAgain(hidden) },
                ),
            onDismissRequest = { chosen = null },
            dismissOnClick = true,
            waitToLoad = true,
        )
    }
}

@Composable
private fun HiddenMessage(
    text: String,
    modifier: Modifier = Modifier,
) = Column(
    verticalArrangement = Arrangement.Center,
    horizontalAlignment = Alignment.CenterHorizontally,
    modifier = modifier.fillMaxSize(),
) {
    Text(
        text = text,
        style = MaterialTheme.typography.titleLarge,
        color = MaterialTheme.colorScheme.onBackground,
    )
}

private const val COLUMNS = 8
