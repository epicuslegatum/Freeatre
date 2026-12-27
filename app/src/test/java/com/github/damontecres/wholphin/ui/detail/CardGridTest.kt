package com.github.damontecres.wholphin.ui.detail

import android.app.Application
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.expandVertically
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.focusable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertIsFocused
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performKeyInput
import androidx.compose.ui.unit.dp
import com.github.damontecres.wholphin.ui.theme.WholphinTheme
import com.github.damontecres.wholphin.ui.util.GlideSizeSpec
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import kotlin.math.abs

@OptIn(ExperimentalTestApi::class)
@Config(application = Application::class, sdk = [34], qualifiers = "w960dp-h540dp-land-television-xhdpi")
@RunWith(RobolectricTestRunner::class)
class CardGridTest {
    @get:Rule
    val rule = createComposeRule()

    private data class Item(
        override val gridId: String,
        override val playable: Boolean = false,
        override val sortName: String = "A",
    ) : CardGridItem

    private val items = List(100) { Item("$it") }

    /** Like a library, with [HEADER] above it that folds away after the first row */
    private fun show(initialPosition: Int = 0) {
        val focus = FocusRequester()
        var showHeader by mutableStateOf(initialPosition < COLUMNS)
        rule.setContent {
            WholphinTheme {
                Column {
                    AnimatedVisibility(showHeader, enter = expandVertically(GlideSizeSpec), exit = shrinkVertically(GlideSizeSpec)) {
                        Spacer(Modifier.fillMaxWidth().height(HEADER.dp))
                    }
                    CardGrid(
                        pager = items,
                        onClickItem = { _, _ -> },
                        onLongClickItem = { _, _ -> },
                        onClickPlay = { _, _ -> },
                        letterPosition = { 62 },
                        gridFocusRequester = focus,
                        showJumpButtons = false,
                        showLetterButtons = true,
                        initialPosition = initialPosition,
                        positionCallback = { columns, position -> showHeader = position < columns },
                        columns = COLUMNS,
                        cardContent = { details ->
                            Box(
                                details.mod
                                    .fillMaxWidth()
                                    .height(150.dp)
                                    .testTag("${details.index}")
                                    .focusable(),
                            )
                        },
                    )
                }
            }
        }
        rule.runOnIdle { focus.requestFocus() }
        rule.waitForIdle()
    }

    private fun press(key: Key) =
        rule.onRoot().performKeyInput {
            keyDown(key)
            keyUp(key)
        }

    private fun top(index: Int) =
        rule
            .onNodeWithTag("$index")
            .getUnclippedBoundsInRoot()
            .top.value

    @Test
    fun `Keeps the focused row in the same place, and stops at the ends`() {
        show()
        assertEquals(HEADER + 16f, top(0), 1f)
        repeat(6) {
            press(Key.DirectionDown)
            rule.waitForIdle()
        }
        rule.onNodeWithTag("30").assertIsFocused()
        assertEquals(RESTING, top(30), 1f)
        press(Key.DirectionRight)
        rule.waitForIdle()
        assertEquals(RESTING, top(31), 1f)
        press(Key.DirectionUp)
        rule.waitForIdle()
        assertEquals(RESTING, top(26), 1f)
        repeat(20) {
            press(Key.DirectionDown)
            rule.waitForIdle()
        }
        assertEquals(540f - 16f - 150f, top(96), 1f)
        repeat(20) {
            press(Key.DirectionUp)
            rule.waitForIdle()
        }
        assertEquals(HEADER + 16f, top(1), 1f)
    }

    @Test
    fun `Moves continuously while held, even as the header folds away`() {
        show()
        rule.mainClock.autoAdvance = false
        val positions = mutableListOf(top(10))
        repeat(4) {
            press(Key.DirectionDown)
            repeat(6) {
                rule.mainClock.advanceTimeByFrame()
                positions += top(10)
            }
        }
        val steps = positions.zipWithNext { a, b -> a - b }
        println("STEPS $steps")
        // Never goes backwards, stops partway or jumps
        assertTrue("$steps", steps.drop(4).all { it > 0f })
        assertTrue("$steps", steps.zipWithNext { a, b -> abs(a - b) }.all { it < 14f })
        rule.mainClock.autoAdvance = true
        rule.waitForIdle()
        rule.onNodeWithTag("20").assertIsFocused()
        assertEquals(RESTING, top(20), 1f)
    }

    @Test
    fun `Opens further down without moving`() {
        show(initialPosition = 40)
        rule.onNodeWithTag("40").assertIsFocused()
        assertEquals(RESTING, top(40), 1f)
    }

    @Test
    fun `Jumping to a letter lands in place`() {
        show()
        rule.mainClock.autoAdvance = true
        press(Key.M)
        rule.waitUntil(5000) { runCatching { rule.onNodeWithTag("62").assertIsFocused() }.isSuccess }
        rule.waitForIdle()
        assertEquals(RESTING, top(62), 1f)
    }

    private companion object {
        const val COLUMNS = 5
        const val HEADER = 120
        const val RESTING = 540 * .3f
    }
}
