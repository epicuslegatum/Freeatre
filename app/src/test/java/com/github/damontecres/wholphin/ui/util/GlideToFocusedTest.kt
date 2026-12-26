package com.github.damontecres.wholphin.ui.util

import android.app.Application
import androidx.compose.foundation.focusable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertIsFocused
import androidx.compose.ui.test.assertLeftPositionInRootIsEqualTo
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performKeyInput
import androidx.compose.ui.test.pressKey
import androidx.compose.ui.test.requestFocus
import androidx.compose.ui.unit.dp
import com.github.damontecres.wholphin.ui.cards.ItemRow
import com.github.damontecres.wholphin.ui.theme.WholphinTheme
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import kotlin.math.abs

@OptIn(ExperimentalTestApi::class)
@Config(application = Application::class, sdk = [34], qualifiers = "w960dp-h540dp-land-television-xhdpi")
@RunWith(RobolectricTestRunner::class)
class GlideToFocusedTest {
    @get:Rule
    val rule = createComposeRule()

    @Before
    fun setup() {
        rule.setContent {
            WholphinTheme {
                ItemRow(
                    title = "Row",
                    items = (0..29).toList(),
                    onClickItem = { _, _ -> },
                    onLongClickItem = { _, _ -> },
                    cardContent = { index, _, modifier, _, _ ->
                        Box(modifier.size(100.dp).testTag("$index").focusable())
                    },
                )
            }
        }
        rule.onNodeWithTag("0").requestFocus()
        rule.waitForIdle()
    }

    private fun press(key: Key) = rule.onRoot().performKeyInput { pressKey(key) }

    private fun left(index: Int) =
        rule
            .onNodeWithTag("$index")
            .getUnclippedBoundsInRoot()
            .left.value

    @Test
    fun `Stays still at the start then keeps the focused item in place`() {
        press(Key.DirectionRight)
        rule.waitForIdle()
        rule.onNodeWithTag("1").assertIsFocused().assertLeftPositionInRootIsEqualTo(132.dp)
        repeat(8) {
            press(Key.DirectionRight)
            rule.waitForIdle()
        }
        rule.onNodeWithTag("9").assertIsFocused().assertLeftPositionInRootIsEqualTo(288.dp)
        press(Key.DirectionLeft)
        rule.waitForIdle()
        rule.onNodeWithTag("8").assertIsFocused().assertLeftPositionInRootIsEqualTo(288.dp)
    }

    @Test
    fun `Moves continuously while held`() {
        repeat(5) {
            press(Key.DirectionRight)
            rule.waitForIdle()
        }
        rule.mainClock.autoAdvance = false
        val positions = mutableListOf<Float>()
        repeat(6) {
            // Unlike pressKey, this doesn't take any time
            rule.onRoot().performKeyInput {
                keyDown(Key.DirectionRight)
                keyUp(Key.DirectionRight)
            }
            repeat(5) {
                rule.mainClock.advanceTimeByFrame()
                positions += left(9)
            }
        }
        val steps = positions.zipWithNext { a, b -> a - b }
        // Never goes backwards, stops partway or jumps
        assertTrue("$steps", steps.drop(4).all { it > 0f })
        assertTrue("$steps", steps.zipWithNext { a, b -> abs(a - b) }.all { it < 8f })
        rule.mainClock.autoAdvance = true
        rule.waitForIdle()
        rule.onNodeWithTag("11").assertIsFocused().assertLeftPositionInRootIsEqualTo(288.dp)
    }
}
