using System.Text.Json.Nodes;

namespace Locket.Core;

/// <summary>
/// Account display & deduplication engine matching Android's rules verbatim:
/// 1) Merge same-bank same-tail accounts (and stale unknown-bank / 0000 rows).
/// 2) Exclude any account (or merged group) with ZERO approved transactions.
/// 3) Split remaining accounts into Visible (!hidden) and Hidden (hidden).
/// 4) Total balance sums only Visible merged accounts with includeInTotal == true.
/// </summary>
public static class AccountDisplay
{
    public sealed record DisplayAccount(
        SyncRecord Primary,
        string BankId,
        string DisplayName,
        string MaskedTail,
        long LatestBalanceRial,
        long LatestBalanceAt,
        bool IncludeInTotal,
        bool Hidden,
        string CardNumber,
        string AccountNumber,
        string Iban,
        string Expiry,
        string Cvv2,
        int ApprovedTxCount,
        int MergedRowCount);

    public sealed record AccountDisplayResult(
        List<DisplayAccount> Visible,
        List<DisplayAccount> Hidden,
        int ExcludedNoTxCount,
        int MergedDuplicateCount)
    {
        public long TotalBalanceRial => Visible
            .Where(a => a.IncludeInTotal)
            .Sum(a => a.LatestBalanceRial);
    }

    public static string NormalizeTail(string? raw)
    {
        if (string.IsNullOrWhiteSpace(raw)) return "0000";
        var digits = new string(Persian.ToLatinDigits(raw).Where(char.IsDigit).ToArray());
        if (digits.Length == 0) return "0000";
        return digits.Length >= 4 ? digits[^4..] : digits.PadLeft(4, '0');
    }

    private static bool IsApprovedTx(SyncRecord tx) =>
        !tx.Deleted && !J.Bool(tx.Payload, "pendingApproval");

    public static AccountDisplayResult Build(
        IEnumerable<SyncRecord> rawAccounts,
        IEnumerable<SyncRecord> rawTransactions)
    {
        var activeAccounts = rawAccounts.Where(a => !a.Deleted).ToList();
        var approvedTxs = rawTransactions.Where(IsApprovedTx).ToList();

        // Count approved transactions per raw bankAccountId.
        var txCountByAccountId = new Dictionary<string, int>(StringComparer.Ordinal);
        foreach (var tx in approvedTxs)
        {
            var accId = J.Str(tx.Payload, "bankAccountId");
            if (accId.Length == 0) continue;
            txCountByAccountId[accId] = txCountByAccountId.GetValueOrDefault(accId) + 1;
        }

        // First assign each account a normalized (bankId, tail) key.
        var keyed = activeAccounts.Select(a =>
        {
            var bankId = J.Str(a.Payload, "bankId", "unknown");
            var cardTail = NormalizeTail(J.Str(a.Payload, "cardNumber"));
            var rawTail = NormalizeTail(J.Str(a.Payload, "maskedTail"));
            var tail = rawTail != "0000" ? rawTail : cardTail;
            return (Record: a, BankId: bankId, Tail: tail);
        }).ToList();

        // Pre-pass: mirror Android's mergeStaleDuplicateAccounts target resolution.
        var resolvedGroupKey = new Dictionary<string, string>(StringComparer.Ordinal);
        foreach (var item in keyed)
        {
            string groupKey;
            if (item.BankId != "unknown" && item.Tail != "0000")
            {
                groupKey = $"{item.BankId}|{item.Tail}";
            }
            else if (item.BankId == "unknown" && item.Tail != "0000")
            {
                var matches = keyed
                    .Where(other => other.Record.Id != item.Record.Id &&
                                    other.BankId != "unknown" &&
                                    other.Tail == item.Tail)
                    .Select(other => $"{other.BankId}|{other.Tail}")
                    .Distinct()
                    .ToList();
                groupKey = matches.Count == 1 ? matches[0] : item.Record.Id;
            }
            else if (item.Tail == "0000" && item.BankId != "unknown")
            {
                var matches = keyed
                    .Where(other => other.Record.Id != item.Record.Id &&
                                    other.BankId == item.BankId &&
                                    other.Tail != "0000")
                    .Select(other => $"{other.BankId}|{other.Tail}")
                    .Distinct()
                    .ToList();
                groupKey = matches.Count == 1 ? matches[0] : item.Record.Id;
            }
            else
            {
                groupKey = item.Record.Id;
            }
            resolvedGroupKey[item.Record.Id] = groupKey;
        }

        var visible = new List<DisplayAccount>();
        var hidden = new List<DisplayAccount>();
        var excludedNoTx = 0;
        var mergedDupes = 0;

        foreach (var group in keyed.GroupBy(x => resolvedGroupKey[x.Record.Id]))
        {
            var members = group.ToList();
            if (members.Count > 1) mergedDupes += members.Count - 1;

            var totalTxCount = members.Sum(m => txCountByAccountId.GetValueOrDefault(m.Record.Id));
            if (totalTxCount <= 0)
            {
                excludedNoTx++;
                continue;
            }

            // Canonical account: earliest createdAt, tie-break lex Id.
            var canonical = members
                .OrderBy(m => J.Long(m.Record.Payload, "createdAt", m.Record.UpdatedAt))
                .ThenBy(m => m.Record.Id, StringComparer.Ordinal)
                .First();

            // Latest metadata winner (for displayName, includeInTotal, hidden).
            var metaWinner = members
                .OrderByDescending(m => m.Record.UpdatedAt)
                .ThenByDescending(m => m.Record.Version)
                .First();

            // Latest balance winner (strictly by latestBalanceAt).
            var balanceWinner = members
                .OrderByDescending(m => J.Long(m.Record.Payload, "latestBalanceAt"))
                .ThenByDescending(m => m.Record.UpdatedAt)
                .First();

            // Prefer canonical bankId/tail when known, else any known member.
            var bankId = members.FirstOrDefault(m => m.BankId != "unknown").BankId ?? canonical.BankId;
            if (string.IsNullOrEmpty(bankId)) bankId = "unknown";
            var tail = members.FirstOrDefault(m => m.Tail != "0000").Tail ?? canonical.Tail;
            if (string.IsNullOrEmpty(tail)) tail = "0000";

            string PickDetail(string field)
            {
                var fromWinner = J.Str(metaWinner.Record.Payload, field);
                if (fromWinner.Length > 0) return fromWinner;
                var fromCanonical = J.Str(canonical.Record.Payload, field);
                if (fromCanonical.Length > 0) return fromCanonical;
                foreach (var m in members.OrderByDescending(x => x.Record.UpdatedAt))
                {
                    var v = J.Str(m.Record.Payload, field);
                    if (v.Length > 0) return v;
                }
                return "";
            }

            var isHidden = J.Bool(metaWinner.Record.Payload, "hidden");
            var displayName = J.Str(metaWinner.Record.Payload, "displayName");
            if (displayName.Length == 0) displayName = Banks.ById(bankId).NameFa;

            var merged = new DisplayAccount(
                Primary: canonical.Record,
                BankId: bankId,
                DisplayName: displayName,
                MaskedTail: tail,
                LatestBalanceRial: J.Long(balanceWinner.Record.Payload, "latestBalanceRial"),
                LatestBalanceAt: J.Long(balanceWinner.Record.Payload, "latestBalanceAt"),
                IncludeInTotal: J.Bool(metaWinner.Record.Payload, "includeInTotal", true),
                Hidden: isHidden,
                CardNumber: PickDetail("cardNumber"),
                AccountNumber: PickDetail("accountNumber"),
                Iban: PickDetail("iban"),
                Expiry: PickDetail("expiry"),
                Cvv2: PickDetail("cvv2"),
                ApprovedTxCount: totalTxCount,
                MergedRowCount: members.Count);

            if (isHidden) hidden.Add(merged);
            else visible.Add(merged);
        }

        visible = visible
            .OrderByDescending(a => a.IncludeInTotal)
            .ThenByDescending(a => a.LatestBalanceRial)
            .ToList();
        hidden = hidden
            .OrderByDescending(a => a.LatestBalanceRial)
            .ToList();

        return new AccountDisplayResult(visible, hidden, excludedNoTx, mergedDupes);
    }
}
