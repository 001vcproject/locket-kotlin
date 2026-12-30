using System.Security.Cryptography;
using System.Text;

namespace Locket.Core;

/// <summary>Encrypted blob: base64 ciphertext (AES-GCM ct||tag) + base64 12-byte IV. Mirrors Android CipherPayload.</summary>
public sealed record CipherPayload(string CiphertextBase64, string IvBase64);

/// <summary>Wrapped key + KDF parameters. Mirrors Android WrappedKey / key_wraps columns.</summary>
public sealed record WrappedKey(string WrappedBase64, string IvBase64, string SaltBase64, int Iterations);

/// <summary>
/// Byte-for-byte port of Android CryptoEngine (AES-256-GCM + PBKDF2-HMAC-SHA256).
/// PBKDF2 password bytes are the UTF-8 encoding of the secret: Android maps each
/// UTF-8 byte to a char whose low byte is that byte before PBEKeySpec, and
/// PBKDF2WithHmacSHA256 uses the low byte of each char — identical input bytes.
/// </summary>
public static class Crypto
{
    public const int DefaultKdfIterations = 120_000;
    public const int MinKdfIterations = 1_000;
    public const int MaxKdfIterations = 2_000_000;
    public const int MinKdfSaltBytes = 8;
    public const int MaxKdfSaltBytes = 64;
    public const int MaxKdfSecretChars = 4_096;
    private const int KeyBytes = 32;
    private const int GcmIvBytes = 12;
    private const int GcmTagBytes = 16;

    public static bool IsKdfParamsInBounds(int iterations, int? saltBytes = null) =>
        iterations >= MinKdfIterations && iterations <= MaxKdfIterations &&
        (saltBytes is null || (saltBytes >= MinKdfSaltBytes && saltBytes <= MaxKdfSaltBytes));

    public static string B64(byte[] bytes) => Convert.ToBase64String(bytes);
    public static byte[] B64Decode(string s) => Convert.FromBase64String(s);
    public static byte[] RandomBytes(int length) => RandomNumberGenerator.GetBytes(length);
    public static byte[] GenerateDek() => RandomBytes(KeyBytes);

    /// <summary>PBKDF2-HMAC-SHA256, 256-bit output, secret as UTF-8 bytes.</summary>
    public static byte[] DeriveKey(string secret, byte[] salt, int iterations = DefaultKdfIterations)
    {
        if (!IsKdfParamsInBounds(iterations, salt.Length))
            throw new ArgumentException("KDF parameters out of bounds");
        if (secret.Length > MaxKdfSecretChars)
            throw new ArgumentException("KDF secret too long");
        var passwordBytes = Encoding.UTF8.GetBytes(secret);
        try
        {
            return Rfc2898DeriveBytes.Pbkdf2(passwordBytes, salt, iterations, HashAlgorithmName.SHA256, KeyBytes);
        }
        finally
        {
            CryptographicOperations.ZeroMemory(passwordBytes);
        }
    }

    /// <summary>Domain-separated GoTrue auth secret (never the raw password). Deterministic per (email, password).</summary>
    public static string DeriveAuthSecret(string password, string email, int iterations = DefaultKdfIterations)
    {
        var salt = SHA256.HashData(Encoding.UTF8.GetBytes(
            "locket-auth-salt-v1|" + email.Trim().ToLowerInvariant()));
        var derived = DeriveKey("locket-auth-secret-v1|" + password, salt, iterations);
        try { return B64(derived); }
        finally { CryptographicOperations.ZeroMemory(derived); }
    }

    /// <summary>Domain-separated DEK wrapping secret, distinct from the auth secret.</summary>
    public static string DeriveDekWrappingSecret(string password) => "locket-dek-wrap-v1|" + password;

    public static string Sha256Hex(string input)
    {
        var digest = SHA256.HashData(Encoding.UTF8.GetBytes(input));
        return Convert.ToHexString(digest).ToLowerInvariant();
    }

    public static CipherPayload EncryptAesGcm(byte[] plaintext, byte[] keyBytes, byte[]? aad = null)
    {
        var iv = RandomBytes(GcmIvBytes);
        var ciphertext = new byte[plaintext.Length];
        var tag = new byte[GcmTagBytes];
        using var aes = new AesGcm(keyBytes, GcmTagBytes);
        aes.Encrypt(iv, plaintext, ciphertext, tag, aad);
        // Java Cipher.doFinal returns ct||tag concatenated; match that layout.
        var combined = new byte[ciphertext.Length + tag.Length];
        Buffer.BlockCopy(ciphertext, 0, combined, 0, ciphertext.Length);
        Buffer.BlockCopy(tag, 0, combined, ciphertext.Length, tag.Length);
        return new CipherPayload(B64(combined), B64(iv));
    }

    /// <summary>Returns null on any authentication/format failure (Android: AppError.EncryptionFailed).</summary>
    public static byte[]? DecryptAesGcm(CipherPayload payload, byte[] keyBytes, byte[]? aad = null)
    {
        try
        {
            var iv = B64Decode(payload.IvBase64);
            var combined = B64Decode(payload.CiphertextBase64);
            if (combined.Length < GcmTagBytes) return null;
            var ciphertext = combined[..^GcmTagBytes];
            var tag = combined[^GcmTagBytes..];
            var plaintext = new byte[ciphertext.Length];
            using var aes = new AesGcm(keyBytes, GcmTagBytes);
            aes.Decrypt(iv, ciphertext, tag, plaintext, aad);
            return plaintext;
        }
        catch
        {
            return null;
        }
    }

    public static CipherPayload EncryptString(string plaintext, byte[] keyBytes, byte[]? aad = null) =>
        EncryptAesGcm(Encoding.UTF8.GetBytes(plaintext), keyBytes, aad);

    public static string? DecryptString(CipherPayload payload, byte[] keyBytes, byte[]? aad = null)
    {
        var bytes = DecryptAesGcm(payload, keyBytes, aad);
        return bytes is null ? null : Encoding.UTF8.GetString(bytes);
    }

    public static WrappedKey WrapWithSecret(byte[] plaintext, string secret, int iterations = DefaultKdfIterations)
    {
        var salt = RandomBytes(16);
        var kek = DeriveKey(secret, salt, iterations);
        try
        {
            var payload = EncryptAesGcm(plaintext, kek);
            return new WrappedKey(payload.CiphertextBase64, payload.IvBase64, B64(salt), iterations);
        }
        finally { CryptographicOperations.ZeroMemory(kek); }
    }

    public static byte[]? UnwrapWithSecret(WrappedKey wrapped, string secret)
    {
        byte[] salt;
        try { salt = B64Decode(wrapped.SaltBase64); }
        catch { return null; }
        if (!IsKdfParamsInBounds(wrapped.Iterations, salt.Length) || secret.Length > MaxKdfSecretChars)
            return null;
        var kek = DeriveKey(secret, salt, wrapped.Iterations);
        try
        {
            return DecryptAesGcm(new CipherPayload(wrapped.WrappedBase64, wrapped.IvBase64), kek);
        }
        finally { CryptographicOperations.ZeroMemory(kek); }
    }
}
