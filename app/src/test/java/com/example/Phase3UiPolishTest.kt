package com.example

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.AccountBalance
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.assertHeightIsAtLeast
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.click
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import com.example.ui.components.EditorialEmptyState
import com.example.ui.components.SecurityEmptyState
import com.example.ui.screens.BalanceSparklineChart
import com.example.ui.screens.computeSparklineIndexForX
import com.example.ui.screens.computeSparklineX
import com.example.ui.theme.LocketTheme
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class Phase3UiPolishTest {

    @get:Rule
    val composeRule = createComposeRule()

    @Test
    fun sparklineIndexForX_mapsLtrEdgesMidpointAndClampsSafely() {
        assertEquals(0, computeSparklineIndexForX(x = 0f, count = 5, width = 200f))
        assertEquals(4, computeSparklineIndexForX(x = 200f, count = 5, width = 200f))
        assertEquals(2, computeSparklineIndexForX(x = 100f, count = 5, width = 200f))
        assertEquals(1, computeSparklineIndexForX(x = 50f, count = 5, width = 200f))
        assertEquals(3, computeSparklineIndexForX(x = 150f, count = 5, width = 200f))

        // Out-of-bounds clamping
        assertEquals(0, computeSparklineIndexForX(x = -40f, count = 5, width = 200f))
        assertEquals(4, computeSparklineIndexForX(x = 340f, count = 5, width = 200f))

        // Degenerate edge cases
        assertEquals(0, computeSparklineIndexForX(x = 100f, count = 1, width = 200f))
        assertEquals(0, computeSparklineIndexForX(x = 100f, count = 0, width = 200f))
        assertEquals(0, computeSparklineIndexForX(x = 100f, count = 5, width = 0f))

        // Round-trip consistency with computeSparklineX
        val count = 7
        val width = 300f
        for (i in 0 until count) {
            val x = computeSparklineX(i, count, width)
            assertEquals(i, computeSparklineIndexForX(x, count, width))
        }
    }

    @Test
    fun balanceSparklineChart_tapScrubsLtrInsideRtlLayout_andRetapClears() {
        var selected by mutableStateOf<Int?>(null)
        composeRule.setContent {
            LocketTheme(darkTheme = false) {
                CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Rtl) {
                    BalanceSparklineChart(
                        points = listOf(10f, 20f, 15f, 30f, 25f),
                        lineColor = Color(0xFF007A5E),
                        selectedIndex = selected,
                        onSelectedIndexChange = { selected = it },
                        modifier = Modifier
                            .width(200.dp)
                            .height(80.dp)
                            .testTag("test_sparkline")
                    )
                }
            }
        }

        // Tap near the left edge: earliest point (index 0) even inside RTL layout
        composeRule.onNodeWithTag("test_sparkline").performTouchInput {
            click(Offset(x = 4f, y = height / 2f))
        }
        composeRule.waitForIdle()
        assertEquals(0, selected)

        // Tap near the right edge: latest point (index 4)
        composeRule.onNodeWithTag("test_sparkline").performTouchInput {
            click(Offset(x = width - 4f, y = height / 2f))
        }
        composeRule.waitForIdle()
        assertEquals(4, selected)

        // Re-tapping the currently selected index clears the highlight
        composeRule.onNodeWithTag("test_sparkline").performTouchInput {
            click(Offset(x = width - 4f, y = height / 2f))
        }
        composeRule.waitForIdle()
        assertNull(selected)
    }

    @Test
    fun emptyStates_renderCleanlyAtLargeFontScaleInLightAndDark() {
        var dark by mutableStateOf(false)
        composeRule.setContent {
            val baseDensity = LocalDensity.current
            CompositionLocalProvider(
                LocalDensity provides Density(baseDensity.density, fontScale = 1.5f),
                LocalLayoutDirection provides LayoutDirection.Rtl
            ) {
                LocketTheme(darkTheme = dark) {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .verticalScroll(rememberScrollState())
                    ) {
                        EditorialEmptyState(
                            icon = Icons.Rounded.AccountBalance,
                            title = "هنوز موردی ثبت نشده است",
                            description = "برای شروع می‌توانید اولین مورد را اضافه کنید.",
                            actionLabel = "افزودن مورد اول",
                            onAction = {}
                        )
                        SecurityEmptyState(
                            icon = Icons.Rounded.AccountBalance,
                            title = "گاوصندوق خالی است",
                            description = "اطلاعات کاملاً رمزنگاری‌شده ذخیره می‌شوند.",
                            actionLabel = "افزودن ایمیل",
                            onAction = {}
                        )
                    }
                }
            }
        }

        composeRule.onNode(hasText("افزودن مورد اول") and hasClickAction())
            .performScrollTo()
            .assertIsDisplayed()
            .assertHeightIsAtLeast(48.dp)
        composeRule.onNode(hasText("افزودن ایمیل") and hasClickAction())
            .performScrollTo()
            .assertIsDisplayed()
            .assertHeightIsAtLeast(48.dp)

        // Switch to dark theme and confirm both remain displayed
        dark = true
        composeRule.waitForIdle()
        composeRule.onNodeWithText("هنوز موردی ثبت نشده است").performScrollTo().assertIsDisplayed()
        composeRule.onNodeWithText("گاوصندوق خالی است").performScrollTo().assertIsDisplayed()
    }
}
