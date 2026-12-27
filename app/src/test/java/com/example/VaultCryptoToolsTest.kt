package com.example

import com.example.modules.vault.PasswordGenerator
import com.example.modules.vault.TotpAlgorithm
import com.example.modules.vault.TotpConfig
import com.example.modules.vault.TotpEngine
import org.junit.Assert.*
import org.junit.Test

class VaultCryptoToolsTest {

    @Test
    fun `rfc 6238 official sha1 test vector matches exactly`() {
        // RFC 6238 secret "12345678901234567890" in Base32
        val cfg = TotpConfig(
            secretBase32 = "GEZDGNBVGY3TQOJQGEZDGNBVGY3TQOJQ",
            algorithm = TotpAlgorithm.SHA1,
            digits = 8,
            periodSeconds = 30
        )
        assertEquals("94287082", TotpEngine.generateCode(cfg, epochSeconds = 59L).getOrNull())
    }

    @Test
    fun `malformed totp key warns cleanly instead of silent failure`() {
        val cfg = TotpConfig(secretBase32 = "NOT!VALID@BASE32", digits = 6)
        assertFalse(TotpEngine.generateCode(cfg).isOk)
    }

    @Test
    fun `password generator enforces length bounds and excludes ambiguous chars`() {
        val pwd = PasswordGenerator.generate(length = 24, excludeAmbiguous = true)
        assertEquals(24, pwd.length)
        assertFalse(pwd.any { it in "Il1O0" })
        assertEquals(4, PasswordGenerator.evaluateStrength(pwd).score)

        val clamped = PasswordGenerator.generate(length = 3)
        assertEquals(8, clamped.length)
    }
}
