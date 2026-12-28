package com.example

import android.content.Context
import androidx.compose.ui.graphics.Color
import androidx.test.core.app.ApplicationProvider
import com.example.core.crypto.CryptoEngine
import com.example.core.crypto.InMemoryKeystoreProvider
import com.example.core.crypto.PinLockManager
import com.example.core.data.LocketSettings
import com.example.ui.theme.LocketColors
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class Stage3HardeningTest {

    @Test
    fun `T06 outer keystore wrap removes offline pin hash and verifies strictly via GCM tag`() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val prefs = context.getSharedPreferences("locket_lock_prefs", Context.MODE_PRIVATE)
        prefs.edit().clear().commit()

        val keystore = InMemoryKeystoreProvider()
        val pinLock = PinLockManager(context, keystore, pinKdfIterations = 1_000)
        val dek = CryptoEngine.generateDek()
        val dbKey = pinLock.generateDatabaseKey()
        val accId = "acc_t06"

        assertTrue(pinLock.setPin("4826").isOk)
        assertNotNull(prefs.getString("pin_hash", null))

        assertTrue(pinLock.storePinWrappedKeys(accId, "4826", dek, dbKey).isOk)
        // Separate offline-crackable PIN hash and raw inner fields must be removed after wrapping
        assertNull(prefs.getString("pin_hash", null))
        assertNull(prefs.getString("pin_salt", null))
        assertNull(prefs.getString("bundle_ct_$accId", null))
        assertNotNull(prefs.getString("bundle_ks_ct_$accId", null))
        assertTrue(pinLock.hasPin)
        assertTrue(pinLock.hasPinWrappedKeys(accId))

        // verifyPinForAccount rejects wrong PIN and increments lockout
        val bad = pinLock.verifyPinForAccount(accId, "0000")
        assertTrue(bad.isOk)
        assertEquals(false, bad.getOrNull())
        assertEquals(1, pinLock.failedAttempts)

        // verifyPinForAccount succeeds on exact PIN (including Persian digits) and resets lockout
        val good = pinLock.verifyPinForAccount(accId, "۴۸۲۶")
        assertTrue(good.isOk)
        assertEquals(true, good.getOrNull())
        assertEquals(0, pinLock.failedAttempts)

        // Unlocking returns exact original 32-byte keys
        val unlocked = pinLock.unlockKeysWithPin(accId, "4826").getOrNull()!!
        assertArrayEquals(dek, unlocked.accountDek)
        assertArrayEquals(dbKey, unlocked.databaseKey)
        unlocked.zeroize()
    }

    @Test
    fun `T06 legacy un-outer-wrapped bundle migrates transparently to keystore outer wrap`() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val prefs = context.getSharedPreferences("locket_lock_prefs", Context.MODE_PRIVATE)
        prefs.edit().clear().commit()

        val keystore = InMemoryKeystoreProvider()
        val pinLock = PinLockManager(context, keystore, pinKdfIterations = 1_000)
        val dek = CryptoEngine.generateDek()
        val dbKey = pinLock.generateDatabaseKey()
        val accId = "acc_t06_legacy"

        // Simulate legacy inner-only storage (no outer Keystore wrap)
        val bundleJson = org.json.JSONObject()
            .put("dek", CryptoEngine.b64Encode(dek))
            .put("dbk", CryptoEngine.b64Encode(dbKey))
            .toString()
            .toByteArray(Charsets.UTF_8)
        val wrapped = CryptoEngine.wrapDekWithSecret(bundleJson, "7531", 1_000)
        prefs.edit()
            .putString("bundle_ct_$accId", wrapped.wrappedBase64)
            .putString("bundle_iv_$accId", wrapped.ivBase64)
            .putString("bundle_salt_$accId", wrapped.saltBase64)
            .putInt("bundle_iter_$accId", wrapped.iterations)
            .commit()

        val unlocked = pinLock.unlockKeysWithPin(accId, "7531").getOrNull()!!
        assertArrayEquals(dek, unlocked.accountDek)
        assertArrayEquals(dbKey, unlocked.databaseKey)
        unlocked.zeroize()

        // After unlock, bundle must now be outer-wrapped and raw legacy fields removed
        assertNull(prefs.getString("bundle_ct_$accId", null))
        assertNotNull(prefs.getString("bundle_ks_ct_$accId", null))
    }

    @Test
    fun `T17 screen protection defaults true and stays device-local`() {
        val settings = LocketSettings()
        assertTrue(settings.screenProtectionEnabled)
        assertFalse(settings.toSyncableMap().containsKey("screenProtectionEnabled"))
        assertFalse(settings.toSyncableMap().containsKey("clipboardClearSeconds"))
        assertFalse(settings.toSyncableMap().containsKey("fingerprintEnabled"))
    }

    @Test
    fun `U07 core UI color tokens meet WCAG AA contrast ratio`() {
        val white = Color.White
        assertContrastAtLeast("White on RoyalBlue primary button", white, LocketColors.RoyalBlue, 4.5)
        assertContrastAtLeast("White on ErrorDarkFill", white, LocketColors.ErrorDarkFill, 4.5)
        assertContrastAtLeast("TextOnDark on MidnightVoid", LocketColors.TextOnDark, LocketColors.MidnightVoid, 4.5)
        assertContrastAtLeast("TextOnDarkMuted on DeepSlate", LocketColors.TextOnDarkMuted, LocketColors.DeepSlate, 4.5)
        assertContrastAtLeast("ElectricSky active tab on dark dock", LocketColors.ElectricSky, Color(0xFF0D1322), 4.5)
        assertContrastAtLeast("TextOnLight on PearlMist", LocketColors.TextOnLight, LocketColors.PearlMist, 4.5)
        assertContrastAtLeast("TextOnLightMuted on white", LocketColors.TextOnLightMuted, white, 4.5)
        assertContrastAtLeast("DepositGreenLight on white", LocketColors.DepositGreenLight, white, 4.5)
        assertContrastAtLeast("WithdrawRedLight on white", LocketColors.WithdrawRedLight, white, 4.5)
        assertContrastAtLeast("WarningAmberLight on white", LocketColors.WarningAmberLight, white, 4.5)
    }

    private fun assertContrastAtLeast(label: String, fg: Color, bg: Color, minRatio: Double) {
        val ratio = contrastRatio(fg, bg)
        assertTrue("$label contrast was %.2f, expected >= %.2f".format(ratio, minRatio), ratio >= minRatio)
    }

    private fun contrastRatio(c1: Color, c2: Color): Double {
        val l1 = relativeLuminance(c1)
        val l2 = relativeLuminance(c2)
        return (max(l1, l2) + 0.05) / (min(l1, l2) + 0.05)
    }

    private fun relativeLuminance(c: Color): Double {
        fun lin(v: Float): Double {
            val d = v.toDouble()
            return if (d <= 0.03928) d / 12.92 else ((d + 0.055) / 1.055).pow(2.4)
        }
        return 0.2126 * lin(c.red) + 0.7152 * lin(c.green) + 0.0722 * lin(c.blue)
    }
}
