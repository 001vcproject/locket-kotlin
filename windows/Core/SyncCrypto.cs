using System.Text;

namespace Locket.Core;

/// <summary>
/// Metadata-bound sync record encryption (AAD v2), byte-identical to Android
/// SyncRecordCrypto: ciphertext carries the "locket-sync-v2:" prefix; the GCM
/// AAD is the length-prefixed (4-byte big-endian) UTF-8 field tuple
/// [domain, accountId-lowercase, recordType, recordId, version, updatedAt, deleted 1/0].
/// Legacy unprefixed ciphertexts decrypt unbound; unknown locket-sync-v* markers fail closed.
/// </summary>
public static class SyncCrypto
{
    public const string V2Prefix = "locket-sync-v2:";
    private const string AnyVersionPrefix = "locket-sync-v";
    private const string AadDomain = "locket-sync-record-aad-v2";

    public static byte[] AadFor(string accountId, string recordType, string recordId,
        long version, long updatedAt, bool deleted)
    {
        var fields = new[]
        {
            AadDomain,
            accountId.Trim().ToLowerInvariant(),
            recordType,
            recordId,
            version.ToString(),
            updatedAt.ToString(),
            deleted ? "1" : "0"
        };
        using var ms = new MemoryStream();
        foreach (var field in fields)
        {
            var bytes = Encoding.UTF8.GetBytes(field);
            ms.WriteByte((byte)(bytes.Length >> 24));
            ms.WriteByte((byte)(bytes.Length >> 16));
            ms.WriteByte((byte)(bytes.Length >> 8));
            ms.WriteByte((byte)bytes.Length);
            ms.Write(bytes, 0, bytes.Length);
        }
        return ms.ToArray();
    }

    public static CipherPayload Encrypt(string accountId, SyncRecord record, byte[] dek)
    {
        var aad = AadFor(accountId, record.Type, record.Id, record.Version, record.UpdatedAt, record.Deleted);
        var payload = Crypto.EncryptString(record.PayloadJsonForSync(), dek, aad);
        return payload with { CiphertextBase64 = V2Prefix + payload.CiphertextBase64 };
    }

    /// <summary>Decrypts an envelope; null = unreadable (quarantine), never a guessed fallback.</summary>
    public static string? Decrypt(Envelope envelope, byte[] dek)
    {
        var stored = envelope.CiphertextBase64;
        if (stored.StartsWith(V2Prefix, StringComparison.Ordinal))
        {
            var aad = AadFor(envelope.AccountId, envelope.RecordType, envelope.RecordId,
                envelope.Version, envelope.UpdatedAt, envelope.Deleted);
            return Crypto.DecryptString(
                new CipherPayload(stored[V2Prefix.Length..], envelope.IvBase64), dek, aad);
        }
        if (stored.StartsWith(AnyVersionPrefix, StringComparison.Ordinal))
            return null; // newer format this build does not understand: fail closed
        return Crypto.DecryptString(new CipherPayload(stored, envelope.IvBase64), dek);
    }
}
