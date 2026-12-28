package com.example

import android.content.Context
import androidx.compose.material3.Text
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.example.core.crypto.AndroidKeystoreProvider
import com.example.core.crypto.CryptoEngine
import com.example.core.data.BankAccountEntity
import com.example.core.data.LocketDatabase
import com.example.core.util.AppResult
import com.example.ui.components.LocketFullScreenEditor
import com.example.ui.theme.LocketTheme
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/**
 * M-16 instrumented tests: real SQLCipher open/migrate, real Android
 * Keystore device-key round trip, and a Compose UI smoke test. These run
 * on the CI emulator (connectedDebugAndroidTest); they are NOT a
 * substitute for owner device testing.
 */
@RunWith(AndroidJUnit4::class)
class Phase3InstrumentedTest {

    @get:Rule
    val composeRule = createComposeRule()

    @Test
    fun sqlCipherEncryptedDatabaseOpensWritesAndReopens() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val accountId = "instrumented_m16_${System.currentTimeMillis()}"
        val dbName = LocketDatabase.databaseNameForAccount(accountId)
        val passphrase = CryptoEngine.generateDek()
        try {
            val db = LocketDatabase.openEncrypted(context, passphrase.copyOf(), accountId)
            val now = System.currentTimeMillis()
            db.accountingDao().upsertBankAccount(
                BankAccountEntity(
                    id = "ba_m16", accountId = accountId, bankId = "mellat",
                    displayName = "ملت", maskedTail = "1234",
                    latestBalanceRial = 1_000_000L, latestBalanceAt = now,
                    createdAt = now, updatedAt = now
                )
            )
            assertEquals(
                1, db.accountingDao().getBankAccountsOnce(accountId).size
            )
            LocketDatabase.closeAndRelease()

            // Reopen with the same key: data survives, schema is current.
            val reopened = LocketDatabase.openEncrypted(
                context, passphrase.copyOf(), accountId
            )
            val accounts = reopened.accountingDao().getBankAccountsOnce(accountId)
            assertEquals(1, accounts.size)
            assertEquals(1_000_000L, accounts.single().latestBalanceRial)
            LocketDatabase.closeAndRelease()

            // The file on disk must not be a plaintext SQLite database.
            val dbFile = context.getDatabasePath(dbName)
            assertTrue(dbFile.exists())
            val header = dbFile.readBytes().take(16).toByteArray()
            assertFalse(
                "SQLCipher file must not carry the plaintext SQLite header",
                String(header, Charsets.US_ASCII).startsWith("SQLite format 3")
            )
        } finally {
            LocketDatabase.closeAndRelease()
            context.deleteDatabase(dbName)
            passphrase.fill(0)
        }
    }

    @Test
    fun androidKeystoreDeviceKeyEncryptDecryptRoundTrip() {
        val provider = AndroidKeystoreProvider()
        val secret = "locket-device-key-probe".toByteArray(Charsets.UTF_8)
        val payload = provider.encryptWithDeviceKey(secret)
        assertFalse(payload.ciphertextBase64.contains("locket-device-key-probe"))
        val decrypted = provider.decryptWithDeviceKey(payload)
        assertTrue(decrypted is AppResult.Ok)
        assertArrayEquals(secret, (decrypted as AppResult.Ok).value)
        // NOTE: the real device key is deliberately NOT cleared here.
    }

    @Test
    fun composeFullScreenEditorRendersOnDevice() {
        composeRule.setContent {
            LocketTheme {
                LocketFullScreenEditor(
                    onDismissRequest = {},
                    title = { Text("ویرایش") },
                    text = { Text("محتوای تمام‌صفحه") },
                    confirmButton = { Text("ذخیره") },
                    dismissButton = { Text("انصراف") }
                )
            }
        }
        composeRule.onNodeWithText("محتوای تمام‌صفحه").assertIsDisplayed()
        composeRule.onNodeWithText("ذخیره").assertIsDisplayed()
    }
}
