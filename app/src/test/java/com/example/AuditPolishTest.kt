package com.example

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.width
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.unit.dp
import com.example.core.data.MarketRateEntity
import com.example.modules.assets.AssetCatalog
import com.example.modules.assets.MarketRatesStatus
import com.example.ui.components.GlassCard
import com.example.ui.components.LiquidSegmentedControl
import com.example.ui.components.LocketAmbientBackground
import com.example.ui.components.LocketPrimaryButton
import com.example.ui.components.LocketRatioBar
import com.example.ui.screens.DailyRatesCard
import com.example.ui.screens.KeypadCircleButton
import com.example.ui.theme.LocalAnimationsEnabled
import com.example.ui.theme.LocalLocketGlass
import com.example.ui.theme.LocketTheme
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import kotlin.math.max
import kotlin.math.min

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class AuditPolishTest {

    @get:Rule
    val composeRule = createComposeRule()

    private fun contrastRatio(fg: Color, bg: Color): Double {
        val l1 = fg.luminance().toDouble()
        val l2 = bg.luminance().toDouble()
        return (max(l1, l2) + 0.05) / (min(l1, l2) + 0.05)
    }

    @Test
    fun darkAndLightThemeTokensMatchAndMeetWcagAA() {
        var darkWarning: Color? = null
        var darkAmberText: Color? = null
        var darkAccent: Color? = null
        var darkCard: Color? = null
        var lightWarning: Color? = null
        var lightAmberText: Color? = null
        var lightAccent: Color? = null
        var lightCard: Color? = null

        composeRule.setContent {
            LocketTheme(darkTheme = true) {
                val g = LocalLocketGlass.current
                darkWarning = g.warningColor
                darkAmberText = g.amberText
                darkAccent = g.accentText
                darkCard = g.glassSurface
            }
            LocketTheme(darkTheme = false) {
                val g = LocalLocketGlass.current
                lightWarning = g.warningColor
                lightAmberText = g.amberText
                lightAccent = g.accentText
                lightCard = g.glassSurface
            }
        }
        composeRule.waitForIdle()

        assertEquals("Dark warningColor must match unified amberText token", darkAmberText, darkWarning)
        assertEquals("Light warningColor must match unified amberText token", lightAmberText, lightWarning)
        assertTrue(
            "Dark amberText must meet WCAG AA (4.5:1) on card surface",
            contrastRatio(darkAmberText!!, darkCard!!) >= 4.5
        )
        assertTrue(
            "Dark accentText must meet WCAG AA (4.5:1) on card surface",
            contrastRatio(darkAccent!!, darkCard!!) >= 4.5
        )
        assertTrue(
            "Light amberText must meet WCAG AA (4.5:1) on card surface",
            contrastRatio(lightAmberText!!, lightCard!!) >= 4.5
        )
        assertTrue(
            "Light accentText must meet WCAG AA (4.5:1) on card surface",
            contrastRatio(lightAccent!!, lightCard!!) >= 4.5
        )
    }

    @Test
    fun ambientBackgroundIdlesImmediatelyWithoutInfiniteLoops() {
        composeRule.setContent {
            LocketTheme(darkTheme = true) {
                LocketAmbientBackground {
                    GlassCard {
                        Text("لاکت آرام")
                    }
                }
            }
        }
        // If LocketAmbientBackground still ran infiniteRepeatable animations,
        // waitForIdle() would time out or keep advancing frames continuously.
        composeRule.waitForIdle()
        composeRule.onNodeWithText("لاکت آرام").assertIsDisplayed()
    }

    @Test
    fun reducedMotionComponentsRenderCleanlyOnNarrowWidth() {
        composeRule.setContent {
            LocketTheme(darkTheme = false) {
                CompositionLocalProvider(LocalAnimationsEnabled provides false) {
                    Box(modifier = Modifier.width(320.dp)) {
                        GlassCard {
                            LocketRatioBar(
                                primaryValue = 700L,
                                secondaryValue = 300L,
                                primaryColor = MaterialTheme.colorScheme.primary,
                                secondaryColor = MaterialTheme.colorScheme.error
                            )
                            LiquidSegmentedControl(
                                options = listOf("همه", "واریز", "برداشت"),
                                selectedIndex = 1,
                                onSelect = {}
                            )
                            LocketPrimaryButton(text = "ادامه", onClick = {})
                            KeypadCircleButton(label = "۵", onClick = {})
                        }
                    }
                }
            }
        }
        composeRule.waitForIdle()
        composeRule.onNodeWithText("ادامه").assertIsDisplayed()
        composeRule.onNodeWithText("۵").assertIsDisplayed()
    }

    @Test
    fun dailyRatesCardRendersHonestOfflineStateWithLastKnownRate() {
        val now = System.currentTimeMillis()
        val rate = MarketRateEntity(
            assetKey = AssetCatalog.GOLD_18K.key,
            priceRial = 65_000_000L,
            changePercent = 1.2,
            changeDirection = "UP",
            fetchedAt = now - 7_200_000L,
            sourceTimeText = "12:00"
        )
        composeRule.setContent {
            LocketTheme(darkTheme = true) {
                DailyRatesCard(
                    rates = mapOf(rate.assetKey to rate),
                    status = MarketRatesStatus(
                        isRefreshing = false,
                        lastFetchedAt = rate.fetchedAt,
                        isOfflineOrError = true,
                        errorFa = "عدم دسترسی به اینترنت"
                    ),
                    otherAssetsValuation = null,
                    hideAmounts = false,
                    onRefresh = {},
                    onOpenOtherAssets = {}
                )
            }
        }
        composeRule.waitForIdle()
        composeRule.onNodeWithText("نرخ روز").assertIsDisplayed()
        composeRule.onNodeWithText("آفلاین").assertIsDisplayed()
    }
}
