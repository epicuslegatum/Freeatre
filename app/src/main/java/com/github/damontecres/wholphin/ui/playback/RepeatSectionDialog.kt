package com.github.damontecres.wholphin.ui.playback

import android.text.format.DateUtils
import android.view.Gravity
import androidx.annotation.StringRes
import androidx.compose.foundation.background
import androidx.compose.foundation.focusable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onKeyEvent
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.compose.ui.window.DialogWindowProvider
import androidx.media3.common.Player
import androidx.tv.material3.Icon
import androidx.tv.material3.MaterialTheme
import androidx.tv.material3.Text
import com.github.damontecres.wholphin.R
import com.github.damontecres.wholphin.ui.AppColors
import com.github.damontecres.wholphin.ui.FontAwesome
import com.github.damontecres.wholphin.ui.components.Button
import com.github.damontecres.wholphin.ui.components.TextButton
import com.github.damontecres.wholphin.ui.tryRequestFocus
import kotlinx.coroutines.delay

/**
 * Choose the start and end of a section to repeat. The video is paused and shows the frame at
 * whichever time is being changed.
 */
@Composable
fun RepeatSectionDialog(
    player: Player,
    current: RepeatSection?,
    onStart: (RepeatSection) -> Unit,
    onContinue: () -> Unit,
    onDismissRequest: () -> Unit,
) {
    val durationMs = remember { player.duration }
    val originalPosition = remember { player.currentPosition }
    val wasPlaying = remember { player.playWhenReady }
    var section by remember {
        mutableStateOf(current ?: RepeatSection.startingAt(originalPosition, durationMs))
    }
    var previewMs by remember { mutableStateOf<Long?>(null) }
    val focusRequester = remember { FocusRequester() }

    LaunchedEffect(Unit) {
        player.pause()
        focusRequester.tryRequestFocus()
    }
    LaunchedEffect(previewMs) {
        previewMs?.let {
            // Wait for a pause in button presses before seeking
            delay(300)
            player.seekTo(it)
        }
    }
    val restore = {
        if (previewMs != null) player.seekTo(originalPosition)
        if (wasPlaying) player.play()
    }

    Dialog(
        onDismissRequest = {
            restore()
            onDismissRequest()
        },
        properties = DialogProperties(usePlatformDefaultWidth = false),
    ) {
        (LocalView.current.parent as? DialogWindowProvider)?.window?.let {
            it.setDimAmount(0f)
            it.setGravity(Gravity.BOTTOM)
        }
        Column(
            verticalArrangement = Arrangement.spacedBy(8.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            modifier =
                Modifier
                    .padding(bottom = 32.dp)
                    .width(320.dp)
                    .background(AppColors.TransparentBlack75, shape = RoundedCornerShape(16.dp))
                    .padding(16.dp),
        ) {
            TimeRow(
                label = R.string.repeat_section_start,
                timeMs = section.startMs,
                onMove = {
                    section = section.moveStart(it, durationMs)
                    previewMs = section.startMs
                },
                modifier = Modifier.focusRequester(focusRequester),
            )
            TimeRow(
                label = R.string.repeat_section_end,
                timeMs = section.endMs,
                onMove = {
                    section = section.moveEnd(it, durationMs)
                    previewMs = section.endMs
                },
            )
            Row(
                horizontalArrangement = Arrangement.spacedBy(16.dp),
                modifier = Modifier.padding(top = 8.dp),
            ) {
                TextButton(
                    stringRes = R.string.repeat_section,
                    onClick = {
                        onDismissRequest()
                        onStart(section)
                    },
                )
                if (current != null) {
                    TextButton(
                        stringRes = R.string.continue_string,
                        onClick = {
                            player.seekTo(originalPosition)
                            onDismissRequest()
                            onContinue()
                        },
                    )
                }
            }
        }
    }
}

/**
 * A time that can be changed with left & right on the d-pad
 */
@Composable
private fun TimeRow(
    @StringRes label: Int,
    timeMs: Long,
    onMove: (Long) -> Unit,
    modifier: Modifier = Modifier,
) {
    var focused by remember { mutableStateOf(false) }
    val contentColor =
        if (focused) MaterialTheme.colorScheme.inverseOnSurface else MaterialTheme.colorScheme.onSurface
    Row(
        verticalAlignment = Alignment.CenterVertically,
        modifier =
            modifier
                .fillMaxWidth()
                .onFocusChanged { focused = it.isFocused }
                .onKeyEvent {
                    val direction =
                        when (it.key) {
                            Key.DirectionLeft -> -1
                            Key.DirectionRight -> 1
                            else -> 0
                        }
                    if (direction != 0 && it.type == KeyEventType.KeyDown) {
                        onMove(direction * RepeatSection.stepMs(it.nativeKeyEvent.repeatCount))
                    }
                    direction != 0
                }.focusable()
                .background(
                    if (focused) MaterialTheme.colorScheme.inverseSurface else AppColors.TransparentBlack25,
                    shape = RoundedCornerShape(8.dp),
                ).padding(horizontal = 16.dp, vertical = 8.dp),
    ) {
        Text(
            text = stringResource(label),
            color = contentColor,
            style = MaterialTheme.typography.titleMedium,
            modifier = Modifier.weight(1f),
        )
        Text(
            text = stringResource(R.string.fa_caret_left),
            color = contentColor,
            fontFamily = FontAwesome,
        )
        Text(
            text = DateUtils.formatElapsedTime(timeMs / 1000),
            color = contentColor,
            textAlign = TextAlign.Center,
            style = MaterialTheme.typography.titleMedium,
            modifier = Modifier.width(88.dp),
        )
        Text(
            text = stringResource(R.string.fa_caret_right),
            color = contentColor,
            fontFamily = FontAwesome,
        )
    }
}

/**
 * Shown while a section is repeating. It fades back after a moment to keep out of the way.
 */
@Composable
fun RepeatContinueButton(
    onClick: () -> Unit,
    onDirection: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val focusRequester = remember { FocusRequester() }
    var faded by remember { mutableStateOf(false) }
    LaunchedEffect(Unit) {
        focusRequester.tryRequestFocus()
        delay(4_000)
        faded = true
    }
    Button(
        onClick = onClick,
        contentPadding = PaddingValues(horizontal = 12.dp, vertical = 4.dp),
        contentHeight = 32.dp,
        modifier =
            modifier
                .alpha(if (faded) .4f else 1f)
                .focusRequester(focusRequester)
                .onPreviewKeyEvent {
                    if (isDirectionalDpad(it)) {
                        if (it.type == KeyEventType.KeyUp) onDirection()
                        true
                    } else {
                        false
                    }
                },
    ) {
        Icon(
            painter = painterResource(R.drawable.baseline_play_arrow_24),
            contentDescription = null,
            modifier = Modifier.size(20.dp),
        )
        Text(
            text = stringResource(R.string.continue_string),
            modifier = Modifier.padding(start = 4.dp),
        )
    }
}
