package com.example

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.width
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import androidx.compose.material3.Text
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithContentDescription
import androidx.compose.ui.test.assertHeightIsAtLeast
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import com.example.core.util.JalaliDate
import com.example.ui.components.GlassCard
import com.example.ui.components.JalaliDatePickerDialog
import com.example.ui.components.GlassSearchBar
import com.example.ui.components.LiquidSegmentedControl
import com.example.ui.components.LocketPrimaryButton
import com.example.ui.components.LocketSectionHeader
import com.example.ui.components.PrivacyAmountText
import com.example.ui.components.accessibleTint
import com.example.ui.components.contrastRatio
import com.example.ui.components.locketDockClearance
import com.example.ui.screens.BalanceSparklineChart
import com.example.ui.theme.LocketDarkScheme
import com.example.ui.theme.LocketLightScheme
import com.example.ui.screens.KeypadCircleButton
import com.example.ui.theme.LocketTheme
import org.junit.Assert.assertEquals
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

    @Test
    fun dockClearanceGrowsWithNavInsetAndFontScale() {
        // Baseline keeps the old 120dp look with gesture navigation...
        assertEquals(120.dp, locketDockClearance(1f, 0.dp))
        // ...but 3-button navigation and large fonts push content clear.
        assertEquals(168.dp, locketDockClearance(1f, 48.dp))
        assertTrue(locketDockClearance(1.4f, 48.dp) > 190.dp)
        assertTrue(locketDockClearance(2f, 0.dp) <= locketDockClearance(1.4f, 0.dp))
    }

    @Test
    fun brandTintsReachAaContrastInBothThemes() {
        // Gold / cyan / mint asset and bank tints are unreadable raw.
        for (tint in listOf(Color(0xFFD4A017), Color(0xFF06B6D4), Color(0xFF10B981), Color(0xFFF59E0B))) {
            assertTrue(
                "light $tint",
                contrastRatio(accessibleTint(tint, isDark = false), Color.White) >= 4.5f
            )
            assertTrue(
                "dark $tint",
                contrastRatio(accessibleTint(tint, isDark = true), Color(0xFF131822)) >= 4.5f
            )
        }
        // A very dark tint must lighten on the dark canvas.
        assertTrue(
            contrastRatio(accessibleTint(Color(0xFF1E3A8A), isDark = true), Color(0xFF131822)) >= 4.5f
        )
    }

    @Test
    fun materialSchemeContainerRolesAreReadable() {
        for (scheme in listOf(LocketLightScheme, LocketDarkScheme)) {
            assertTrue(contrastRatio(scheme.onErrorContainer, scheme.errorContainer) >= 4.5f)
            assertTrue(contrastRatio(scheme.onTertiaryContainer, scheme.tertiaryContainer) >= 4.5f)
            assertTrue(contrastRatio(scheme.inverseOnSurface, scheme.inverseSurface) >= 4.5f)
            assertTrue(contrastRatio(scheme.onSurface, scheme.surfaceContainerHigh) >= 4.5f)
            assertTrue(contrastRatio(scheme.onSurfaceVariant, scheme.surfaceContainer) >= 4.5f)
        }
    }

    @Test
    fun searchFieldCarriesLabelAndSectionHeaderIsHeading() {
        composeRule.setContent {
            LocketTheme(darkTheme = false) {
                Column {
                    GlassSearchBar(query = "", onQueryChange = {}, placeholder = "جستجو در یادداشت‌ها")
                    LocketSectionHeader("بخش نمونه", count = 2)
                }
            }
        }
        composeRule.waitForIdle()
        composeRule.onNodeWithContentDescription("جستجو در یادداشت‌ها").assertExists()
        composeRule.onNodeWithText("بخش نمونه")
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.Heading, true))
    }

    @Test
    fun segmentedSegmentsMeet48dpTouchTarget() {
        composeRule.setContent {
            LocketTheme(darkTheme = false) {
                LiquidSegmentedControl(
                    options = listOf("گزینه یک", "گزینه دو"),
                    selectedIndex = 0,
                    onSelect = {}
                )
            }
        }
        composeRule.waitForIdle()
        // The tappable segment (text node's parent chain) is at least 48dp;
        // assert on the label's unmerged ancestors via the tab role node.
        val tabs = composeRule.onAllNodes(
            SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.Tab),
            useUnmergedTree = true
        ).fetchSemanticsNodes()
        assertTrue(tabs.isNotEmpty())
        val density = composeRule.density
        assertTrue(
            "segment height ${tabs.first().size.height}px must be >= 48dp",
            with(density) { tabs.first().size.height.toDp() } >= 48.dp
        )
        composeRule.onNodeWithText("گزینه یک").assertHeightIsAtLeast(1.dp)
    }

    @Test
    fun sparklineExposesSummaryAndJalaliDialogFitsShortScreen() {
        composeRule.setContent {
            LocketTheme(darkTheme = false) {
                Column {
                    BalanceSparklineChart(
                        points = listOf(1f, 3f, 2f),
                        lineColor = Color.Blue,
                        contentDescription = "نمودار روند نمونه",
                        modifier = androidx.compose.ui.Modifier.width(200.dp).height(80.dp)
                    )
                    Box(modifier = androidx.compose.ui.Modifier.height(300.dp)) {
                        JalaliDatePickerDialog(
                            initialDate = JalaliDate(1400, 1, 1),
                            onDismiss = {},
                            onConfirm = {}
                        )
                    }
                }
            }
        }
        composeRule.waitForIdle()
        composeRule.onNodeWithContentDescription("نمودار روند نمونه").assertExists()
        // Confirm action stays reachable (dialog scrolls) on a short screen.
        composeRule.onNodeWithText("تأیید").assertExists()
    }

    @Test
    fun hugeAmountShrinksInsteadOfClippingInNarrowBox() {
        composeRule.setContent {
            LocketTheme(darkTheme = false) {
                Box(modifier = androidx.compose.ui.Modifier.width(110.dp)) {
                    PrivacyAmountText(
                        rial = 987_654_321_000_000L,
                        hideAmounts = false,
                        animateChanges = false
                    )
                }
            }
        }
        composeRule.waitForIdle()
        // Digits are present (shrunk, unit dropped first, never clipped).
        composeRule.onNodeWithText("۹۸", substring = true).assertExists()
    }
}
