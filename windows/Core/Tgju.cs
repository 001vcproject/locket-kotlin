using System.Globalization;
using System.Text.Json.Nodes;

namespace Locket.Core;

public sealed record MarketRate(string AssetKey, long PriceRial, double? ChangePercent,
    string ChangeDirection, string SourceTimeText, long FetchedAt);

/// <summary>
/// TGJU live rates, same allowlisted endpoints and parsing rules as Android
/// TgjuRateClient: HTTPS only, call1 then call2, domestic values are Rial,
/// missing/non-numeric/&lt;=0 keys are omitted — a price is never invented.
/// </summary>
public static class Tgju
{
    public const string PrimaryUrl = "https://call1.tgju.org/ajax.json";
    public const string FallbackUrl = "https://call2.tgju.org/ajax.json";
    private static readonly string[] Endpoints = { PrimaryUrl, FallbackUrl };
    private const long MaxPriceRial = long.MaxValue / 1000L;
    private const int MaxResponseBytes = 4 * 1024 * 1024;

    private static readonly HttpClient Http = new() { Timeout = TimeSpan.FromSeconds(15) };

    public static async Task<List<MarketRate>?> FetchRatesAsync(long? fetchedAtMillis = null)
    {
        var fetchedAt = fetchedAtMillis ?? DateTimeOffset.UtcNow.ToUnixTimeMilliseconds();
        foreach (var endpoint in Endpoints)
        {
            try
            {
                using var req = new HttpRequestMessage(HttpMethod.Get, endpoint);
                req.Headers.TryAddWithoutValidation("Accept", "application/json");
                req.Headers.TryAddWithoutValidation("User-Agent", "LocketWindows/1.0");
                using var res = await Http.SendAsync(req, HttpCompletionOption.ResponseHeadersRead);
                if (!res.IsSuccessStatusCode) continue;
                var bytes = await res.Content.ReadAsByteArrayAsync();
                if (bytes.Length > MaxResponseBytes) continue;
                var parsed = ParseTgjuJson(System.Text.Encoding.UTF8.GetString(bytes), fetchedAt);
                if (parsed.Count > 0) return parsed;
            }
            catch
            {
                // try fallback endpoint
            }
        }
        return null;
    }

    public static List<MarketRate> ParseTgjuJson(string rawJson, long fetchedAtMillis, HashSet<string>? wantedKeys = null)
    {
        var results = new List<MarketRate>();
        if (string.IsNullOrWhiteSpace(rawJson)) return results;
        JsonObject? root;
        try { root = JsonNode.Parse(rawJson) as JsonObject; }
        catch { return results; }
        if (root is null) return results;
        var current = root["current"] as JsonObject ?? root;
        foreach (var key in wantedKeys ?? AssetCatalog.TgjuKeys)
        {
            if (current[key] is not JsonObject obj) continue;
            var price = ParsePriceRial(obj["p"]);
            if (price is null) continue;
            var (direction, signedPct) = ParseChange(obj["dp"], J.Str(obj, "dt"));
            results.Add(new MarketRate(key, price.Value, signedPct, direction,
                SanitizeSourceTime(J.Str(obj, "t")), fetchedAtMillis));
        }
        return results;
    }

    private static long? ParsePriceRial(JsonNode? raw)
    {
        if (raw is null) return null;
        var cleaned = Persian.ToLatinDigits(raw.ToString()).Trim()
            .Replace(",", "").Replace("٬", "").Replace(" ", "");
        if (cleaned.Length == 0) return null;
        long value;
        if (cleaned.Contains('.'))
        {
            if (!double.TryParse(cleaned, NumberStyles.Float, CultureInfo.InvariantCulture, out var d))
                return null;
            if (!double.IsFinite(d) || d <= 0 || d > MaxPriceRial) return null;
            value = (long)Math.Round(d);
        }
        else
        {
            if (!long.TryParse(cleaned, NumberStyles.Integer, CultureInfo.InvariantCulture, out value))
                return null;
        }
        return value is >= 1 and <= MaxPriceRial ? value : null;
    }

    private static (string Direction, double? SignedPct) ParseChange(JsonNode? rawDp, string rawDt)
    {
        var dt = rawDt.Trim().ToLowerInvariant();
        double? pctAbs = null;
        if (rawDp is not null)
        {
            var text = Persian.ToLatinDigits(rawDp.ToString())
                .Replace("%", "").Replace("٪", "").Replace(",", "").Trim();
            if (double.TryParse(text, NumberStyles.Float, CultureInfo.InvariantCulture, out var parsed) &&
                double.IsFinite(parsed) && Math.Abs(parsed) <= 1000.0)
                pctAbs = parsed;
        }
        var dir = dt is "high" or "up" ? "UP"
            : dt is "low" or "down" ? "DOWN"
            : pctAbs > 0 ? "UP"
            : pctAbs < 0 ? "DOWN"
            : "FLAT";
        double? signed = pctAbs is null ? null : dir switch
        {
            "UP" => Math.Abs(pctAbs.Value),
            "DOWN" => -Math.Abs(pctAbs.Value),
            _ => 0.0
        };
        return (dir, signed);
    }

    private static string SanitizeSourceTime(string raw)
    {
        var stripped = System.Text.RegularExpressions.Regex.Replace(raw, "<[^>]*>", "").Trim();
        return stripped.Length > 40 ? stripped[..40] : stripped;
    }
}
