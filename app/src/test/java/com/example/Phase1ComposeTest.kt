package com.example

import android.app.Activity
import android.view.Window
import android.view.WindowManager
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.text.style.TextDirection
import androidx.compose.ui.unit.LayoutDirection
import com.example.ui.components.LtrText
import com.example.ui.components.ScreenCaptureProtectionEffect
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import java.util.concurrent.atomic.AtomicReference

/** Compose-level regression tests for C-04 (FLAG_SECURE) and C-05 (LTR codes). */
@RunWith(RobolectricTestRunner::class)
class Phase1ComposeTest {

    @get:Rule
    val composeRule = createComposeRule()

    @Test
    fun `C-05 TOTP code renders LTR inside RTL layout`() {
        val layoutRef = AtomicReference<TextLayoutResult?>(null)
        composeRule.setContent {
            MaterialTheme {
                CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Rtl) {
                    LtrText(
                        text = "123 456",
                        onTextLayout = { layoutRef.set(it) }
                    )
                }
            }
        }
        composeRule.waitForIdle()
        val layout = layoutRef.get()
        assertNotNull(layout)
        assertEquals(TextDirection.Ltr, layout!!.layoutInput.style.textDirection)
        // First group must be physically left of the second ("123 456", not "456 123").
        val firstGroupLeft = layout.getBoundingBox(0).left
        val secondGroupLeft = layout.getBoundingBox(4).left
        assertTrue(
            "expected LTR order, first=$firstGroupLeft second=$secondGroupLeft",
            firstGroupLeft < secondGroupLeft
        )
    }

    @Test
    fun `C-04 nested Vault effect dispose keeps global FLAG_SECURE`() {
        val windowRef = AtomicReference<Window?>(null)
        val globalEnabled = mutableStateOf(true)
        val showVault = mutableStateOf(true)
        composeRule.setContent {
            val context = LocalContext.current
            windowRef.set((context as? Activity)?.window)
            MaterialTheme {
                // Global setting effect (MainActivity) + nested Vault effect.
                ScreenCaptureProtectionEffect(
                    enabled = globalEnabled.value,
                    bypassEmulatorPreviewGuard = true
                )
                if (showVault.value) {
                    ScreenCaptureProtectionEffect(
                        enabled = true,
                        bypassEmulatorPreviewGuard = true
                    )
                }
            }
        }
        composeRule.waitForIdle()
        val window = windowRef.get()
        assertNotNull(window)
        fun flagSet(): Boolean =
            window!!.attributes.flags and WindowManager.LayoutParams.FLAG_SECURE != 0
        assertTrue(flagSet())

        // Leave Vault: nested effect disposes, global protection must remain.
        showVault.value = false
        composeRule.waitForIdle()
        assertTrue("FLAG_SECURE must survive leaving Vault", flagSet())

        // Turn the global setting off: now the flag clears.
        globalEnabled.value = false
        composeRule.waitForIdle()
        assertTrue(!flagSet())
    }
}
