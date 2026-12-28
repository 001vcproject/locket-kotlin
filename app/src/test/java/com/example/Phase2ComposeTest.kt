package com.example

import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.unit.LayoutDirection
import com.example.ui.PermissionUiState
import com.example.ui.components.SecretTextField
import com.example.ui.screens.ForgotPasswordDialog
import com.example.ui.screens.PermissionSettingsRow
import com.example.ui.screens.PinKeypad
import com.example.ui.screens.VaultItemDetailDialog
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/** Compose regression tests for Phase 2 (H-07, H-09, H-10, H-11, H-13). */
@RunWith(RobolectricTestRunner::class)
class Phase2ComposeTest {

    @get:Rule
    val composeRule = createComposeRule()

    @Test
    fun `H-11 PIN keypad renders 1-2-3 left to right inside RTL`() {
        composeRule.setContent {
            MaterialTheme {
                CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Rtl) {
                    PinKeypad(
                        canShowBiometric = false,
                        onDigit = {},
                        onBackspace = {},
                        onBiometric = {}
                    )
                }
            }
        }
        composeRule.waitForIdle()
        val one = composeRule.onNodeWithTag("pin_key_1").fetchSemanticsNode().boundsInRoot
        val two = composeRule.onNodeWithTag("pin_key_2").fetchSemanticsNode().boundsInRoot
        val three = composeRule.onNodeWithTag("pin_key_3").fetchSemanticsNode().boundsInRoot
        assertTrue("1 must be left of 2: $one vs $two", one.left < two.left)
        assertTrue("2 must be left of 3: $two vs $three", two.left < three.left)
    }

    @Test
    fun `H-07 secret field masks input until reveal toggle`() {
        composeRule.setContent {
            MaterialTheme {
                var value by androidx.compose.runtime.remember { mutableStateOf("") }
                SecretTextField(
                    value = value,
                    onValueChange = { value = it },
                    label = "رمز",
                    testTag = "secret_input"
                )
            }
        }
        composeRule.onNodeWithTag("secret_input").performTextInput("MySecret99")
        composeRule.waitForIdle()
        // Masked: editable text semantics show bullets, not the plain secret.
        fun editableText() = composeRule.onNodeWithTag("secret_input")
            .fetchSemanticsNode().config[SemanticsProperties.EditableText].text
        assertEquals("••••••••••", editableText())
        composeRule.onNodeWithContentDescription("نمایش").performClick()
        composeRule.waitForIdle()
        assertEquals("MySecret99", editableText())
    }

    @Test
    fun `H-09 vault detail shows notes and copies username`() {
        var copiedUsername = false
        var editClicked = false
        composeRule.setContent {
            MaterialTheme {
                VaultItemDetailDialog(
                    title = "بانک",
                    username = "user@example.ir",
                    website = "bank.ir",
                    notes = "یادداشت مهم گاوصندوق",
                    secret = "s3cret",
                    onCopyUsername = { copiedUsername = true },
                    onCopySecret = {},
                    onEdit = { editClicked = true },
                    onDismiss = {}
                )
            }
        }
        composeRule.onNodeWithText("یادداشت مهم گاوصندوق").assertIsDisplayed()
        composeRule.onNodeWithContentDescription("کپی نام کاربری").performClick()
        assertTrue(copiedUsername)
        composeRule.onNodeWithText("ویرایش").performClick()
        assertTrue(editClicked)
    }

    @Test
    fun `H-10 forgot password dialog submits recovery key new password and new PIN`() {
        var submitted: List<String>? = null
        composeRule.setContent {
            MaterialTheme {
                ForgotPasswordDialog(
                    initialEmail = "user@example.ir",
                    onDismiss = {},
                    onSubmit = { email, recovery, password, pin, _ ->
                        submitted = listOf(email, recovery, password, pin)
                    }
                )
            }
        }
        composeRule.onNodeWithTag("forgot_recovery_key").performTextInput("ABCD-1234")
        composeRule.onNodeWithTag("forgot_new_password").performTextInput("NewPassword123")
        composeRule.onNodeWithTag("forgot_new_pin").performTextInput("2468")
        composeRule.waitForIdle()
        // Mismatched confirmations must block submission with an error.
        composeRule.onNodeWithTag("forgot_submit").performClick()
        composeRule.waitForIdle()
        assertEquals(null, submitted)
        // Matching confirmations submit email + recovery + password + PIN.
        composeRule.onNodeWithTag("forgot_confirm_password").performTextInput("NewPassword123")
        composeRule.onNodeWithTag("forgot_confirm_pin").performTextInput("2468")
        composeRule.onNodeWithTag("forgot_submit").performClick()
        composeRule.waitForIdle()
        assertEquals(
            listOf("user@example.ir", "ABCD-1234", "NewPassword123", "2468"),
            submitted
        )
    }

    @Test
    fun `H-13 permanently denied permission offers system settings`() {
        var openedSettings = false
        composeRule.setContent {
            MaterialTheme {
                PermissionSettingsRow(
                    title = "پیامک‌های بانکی",
                    state = PermissionUiState.PERMANENTLY_DENIED,
                    grantedText = "فعال است",
                    deniedText = "مجوز پیامک رد شده است",
                    onRequest = {},
                    onOpenSettings = { openedSettings = true },
                    testTag = "perm_row"
                )
            }
        }
        composeRule.onNodeWithText("مجوز پیامک رد شده است").assertIsDisplayed()
        composeRule.onNodeWithTag("perm_row").performClick()
        assertTrue(openedSettings)
    }
}
