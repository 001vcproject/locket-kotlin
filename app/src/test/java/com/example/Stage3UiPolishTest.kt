package com.example

import androidx.compose.foundation.layout.Column
import androidx.compose.material3.Text
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithContentDescription
import androidx.compose.ui.test.onNodeWithContentDescription
import com.example.core.util.JalaliDate
import com.example.ui.components.GlassCard
import com.example.ui.components.JalaliDatePickerDialog
import com.example.ui.components.LocketPrimaryButton
import com.example.ui.screens.KeypadCircleButton
import com.example.ui.theme.LocketTheme
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * Stage-3 UI polish: every custom clickable must announce itself to
 * TalkBack as a button, and Jalali day cells must expose their full
 * date plus selected state instead of a bare day number.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class Stage3UiPolishTest {

    @get:Rule
    val composeRule = createComposeRule()

    @Test
    fun customClickablesExposeButtonRole() {
        composeRule.setContent {
            LocketTheme(darkTheme = false) {
                Column {
                    LocketPrimaryButton(text = "ادامه", onClick = {})
                    KeypadCircleButton(label = "۵", onClick = {})
                    GlassCard(onClick = {}) { Text("کارت") }
                }
            }
        }
        composeRule.waitForIdle()
        val buttons = composeRule.onAllNodes(
            SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.Button),
            useUnmergedTree = true
        ).fetchSemanticsNodes()
        assertTrue(
            "primary button, keypad key and clickable card must all carry Role.Button, found ${buttons.size}",
            buttons.size >= 3
        )
    }

    @Test
    fun jalaliDayCellExposesFullDateAndSelectedState() {
        val initial = JalaliDate(1400, 1, 1)
        composeRule.setContent {
            LocketTheme(darkTheme = false) {
                JalaliDatePickerDialog(
                    initialDate = initial,
                    onDismiss = {},
                    onConfirm = {}
                )
            }
        }
        composeRule.waitForIdle()
        composeRule.onNodeWithContentDescription(initial.formatLong())
            .assertIsSelected()
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.Button))
        // A neighbouring day is present with its own full date, unselected.
        assertTrue(
            composeRule.onAllNodesWithContentDescription(JalaliDate(1400, 1, 2).formatLong())
                .fetchSemanticsNodes().isNotEmpty()
        )
    }
}
