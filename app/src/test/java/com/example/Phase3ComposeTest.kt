package com.example

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.width
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Sms
import androidx.compose.material3.Button
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import com.example.ui.components.LiquidSegmentedControl
import com.example.ui.components.LocketFullScreenEditor
import com.example.ui.screens.PermissionTile
import com.example.ui.theme.LocketTheme
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * M-06/M-11 Compose regressions: full-screen editors, wrapping
 * permission explanations at fontScale 1.5 on a 360dp screen, and
 * segmented controls that stay usable at large fonts.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [36], qualifiers = "w360dp-h800dp")
class Phase3ComposeTest {

    @get:Rule
    val composeRule = createComposeRule()

    @Test
    fun `M-11 permission explanation wraps fully at fontScale 1_5 on 360dp`() {
        val explanation =
            "این اجازه برای خواندن پیامک‌های بانکی و ثبت خودکار تراکنش‌ها لازم است " +
                "و بدون آن هیچ پیامکی پردازش نمی‌شود"
        composeRule.setContent {
            CompositionLocalProvider(
                LocalDensity provides Density(density = 2f, fontScale = 1.5f)
            ) {
                LocketTheme {
                    Box(Modifier.width(360.dp)) {
                        PermissionTile(
                            icon = Icons.Outlined.Sms,
                            tint = Color(0xFF047857),
                            title = "خواندن پیامک",
                            subtitle = explanation,
                            actionLabel = "فعال‌سازی",
                            onAction = {}
                        )
                    }
                }
            }
        }
        // The full explanation is present and laid out over multiple
        // lines (not ellipsized to one line) at fontScale 1.5.
        val layouts = mutableListOf<androidx.compose.ui.text.TextLayoutResult>()
        composeRule.onNodeWithText(explanation).assertExists()
            .performSemanticsAction(
                androidx.compose.ui.semantics.SemanticsActions.GetTextLayoutResult
            ) { it(layouts) }
        org.junit.Assert.assertTrue(
            "explanation should wrap to multiple lines, lineCount=" +
                layouts.firstOrNull()?.lineCount,
            (layouts.firstOrNull()?.lineCount ?: 0) > 1
        )
    }

    @Test
    fun `M-06 full screen editor shows content and pinned actions`() {
        var confirmed = 0
        var dismissed = 0
        composeRule.setContent {
            LocketTheme {
                LocketFullScreenEditor(
                    onDismissRequest = { dismissed++ },
                    title = { Text("ویرایش یادداشت") },
                    text = {
                        Column {
                            Text("متن یادداشت")
                            Text("خط دوم")
                        }
                    },
                    confirmButton = {
                        Button(onClick = { confirmed++ }) { Text("ذخیره") }
                    },
                    dismissButton = {
                        TextButton(onClick = { dismissed++ }) { Text("انصراف") }
                    }
                )
            }
        }
        composeRule.onNodeWithText("ویرایش یادداشت").assertIsDisplayed()
        composeRule.onNodeWithText("متن یادداشت").assertIsDisplayed()
        composeRule.onNodeWithText("ذخیره").assertIsDisplayed().performClick()
        assertEquals(1, confirmed)
        composeRule.onNodeWithText("انصراف").assertIsDisplayed().performClick()
        assertEquals(1, dismissed)
    }

    @Test
    fun `M-11 segmented control labels stay clickable at fontScale 1_5`() {
        var selected = -1
        composeRule.setContent {
            CompositionLocalProvider(
                LocalDensity provides Density(density = 2f, fontScale = 1.5f)
            ) {
                LocketTheme {
                    Box(Modifier.width(360.dp)) {
                        LiquidSegmentedControl(
                            options = listOf("هزینه", "درآمد", "خنثی"),
                            selectedIndex = 0,
                            onSelect = { selected = it }
                        )
                    }
                }
            }
        }
        composeRule.onNodeWithText("درآمد").assertIsDisplayed().performClick()
        assertEquals(1, selected)
    }
}
