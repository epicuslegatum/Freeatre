package com.github.damontecres.wholphin.ui.components

import android.content.Context
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.github.damontecres.wholphin.R
import com.github.damontecres.wholphin.data.model.BaseItem
import com.github.damontecres.wholphin.services.CompanionError
import com.github.damontecres.wholphin.services.HiddenPin
import com.github.damontecres.wholphin.services.HiddenService
import com.github.damontecres.wholphin.ui.launchDefault
import com.github.damontecres.wholphin.ui.preferences.SetPinFlow
import com.github.damontecres.wholphin.ui.setup.PinEntryCreate
import com.github.damontecres.wholphin.ui.showToast
import com.github.damontecres.wholphin.ui.tryRequestFocus
import com.github.damontecres.wholphin.util.WholphinDispatchers
import dagger.hilt.android.lifecycle.HiltViewModel
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.withContext
import javax.inject.Inject

@HiltViewModel
class HideViewModel
    @Inject
    constructor(
        @param:ApplicationContext private val context: Context,
        private val hiddenService: HiddenService,
    ) : ViewModel() {
        val pin: StateFlow<HiddenPin> = hiddenService.pin

        private var job: Job? = null

        fun hide(
            item: BaseItem,
            everyone: Boolean,
            pin: String?,
            onSuccess: () -> Unit,
            onFailure: () -> Unit,
        ) = change(R.string.hide_done, onSuccess, onFailure) { hiddenService.hide(item, everyone, pin) }

        fun createPin(
            pin: String,
            onSuccess: () -> Unit,
            onFailure: () -> Unit,
        ) = change(null, onSuccess, onFailure) { hiddenService.createPin(pin) }

        private fun change(
            message: Int?,
            onSuccess: () -> Unit,
            onFailure: () -> Unit,
            action: suspend () -> CompanionError?,
        ) {
            // Pressing it again while waiting does nothing
            if (job?.isActive == true) return
            job =
                viewModelScope.launchDefault {
                    val error = action()
                    val text = if (error != null) error.describe(context) else message?.let { context.getString(it) }
                    text?.let { showToast(context, it) }
                    withContext(WholphinDispatchers.Main) {
                        if (error == null) onSuccess() else onFailure()
                    }
                }
        }

        fun explainMissingPin() {
            viewModelScope.launchDefault { showToast(context, context.getString(R.string.hide_no_pin)) }
        }
    }

/**
 * Why the companion didn't do something
 */
fun CompanionError.describe(context: Context): String =
    when {
        code == null -> context.getString(R.string.companion_unreachable)

        // An older version doesn't know what's being asked
        code == 404 -> context.getString(R.string.companion_outdated)

        reason != null -> reason

        else -> context.getString(R.string.companion_stopped)
    }

private enum class HideStep {
    CHOOSE,
    ENTER_PIN,
    CREATE_PIN,
}

/**
 * Asks who to hide something from, and for the PIN if that's everyone
 */
@Composable
fun HideDialog(
    item: BaseItem,
    onHidden: () -> Unit,
    onDismissRequest: () -> Unit,
    viewModel: HideViewModel = hiltViewModel(),
) {
    val pin by viewModel.pin.collectAsState()
    var step by remember { mutableStateOf(HideStep.CHOOSE) }
    var attempt by remember { mutableIntStateOf(0) }

    fun hideForEveryone(pin: String) {
        viewModel.hide(item, true, pin, onSuccess = onHidden, onFailure = { attempt++ })
    }

    when (step) {
        HideStep.CHOOSE -> {
            HideChoice(
                title = stringResource(if (item.data.seriesId == null) R.string.hide else R.string.hide_show),
                onClickMe = { viewModel.hide(item, false, null, onSuccess = onHidden, onFailure = {}) },
                onClickEveryone = {
                    when (pin) {
                        HiddenPin.CAN_CREATE -> step = HideStep.CREATE_PIN

                        HiddenPin.MISSING -> viewModel.explainMissingPin()

                        // If it isn't known, then the companion will say
                        HiddenPin.SET, HiddenPin.UNKNOWN -> step = HideStep.ENTER_PIN
                    }
                },
                onDismissRequest = onDismissRequest,
            )
        }

        HideStep.ENTER_PIN -> {
            BasicDialog(onDismissRequest = onDismissRequest) {
                PinPrompt(attempt = attempt, onConfirm = ::hideForEveryone, modifier = Modifier.padding(16.dp))
            }
        }

        HideStep.CREATE_PIN -> {
            SetPinFlow(
                currentPin = null,
                onAddPin = { new ->
                    viewModel.createPin(new, onSuccess = { hideForEveryone(new) }, onFailure = onDismissRequest)
                },
                onRemovePin = {},
                onDismissRequest = onDismissRequest,
                title = R.string.hide_create_pin,
            )
        }
    }
}

@Composable
fun HideChoice(
    title: String,
    onClickMe: () -> Unit,
    onClickEveryone: () -> Unit,
    onDismissRequest: () -> Unit,
) = DialogPopup(
    showDialog = true,
    title = title,
    dialogItems =
        listOf(
            DialogItem(R.string.hide_for_me, R.string.fa_user, onClick = onClickMe),
            DialogItem(R.string.hide_for_everyone, R.string.fa_users, onClick = onClickEveryone),
        ),
    onDismissRequest = onDismissRequest,
    dismissOnClick = false,
    waitToLoad = false,
    elevation = 3.dp,
)

/**
 * Asks for the PIN, starting again whenever [attempt] changes
 */
@Composable
fun PinPrompt(
    attempt: Int,
    onConfirm: (String) -> Unit,
    modifier: Modifier = Modifier,
) = key(attempt) {
    val focusRequester = remember { FocusRequester() }
    LaunchedEffect(Unit) { focusRequester.tryRequestFocus() }
    PinEntryCreate(
        title = R.string.enter_pin,
        onTextChange = {},
        // Letting go of the button after a wrong one would otherwise count as another try
        onConfirm = { if (it.length >= MIN_LENGTH) onConfirm(it) },
        modifier = modifier.focusRequester(focusRequester),
    )
}

private const val MIN_LENGTH = 4
