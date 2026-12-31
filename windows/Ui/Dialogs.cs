using System.Text.Json.Nodes;
using Avalonia;
using Avalonia.Controls;
using Avalonia.Layout;
using Avalonia.Media;
using Locket.Core;

namespace Locket.Ui;

/// <summary>Modal RTL form dialog + every CRUD dialog. All writes go through
/// AppController.Mutate (version bump + outbox + encrypted store + debounced sync).</summary>
public static class Dialogs
{
    public sealed class Form
    {
        public required Window Window { get; init; }
        public required TextBlock Error { get; init; }
        public void SetError(string message) => Error.Text = message;
    }

    /// <summary>Shows a form; onSave returns an error string or null (null closes with true).</summary>
    public static async Task<bool> ShowForm(Window owner, string title,
        List<Control> fields, Func<Form, string?> onSave, string saveText = "ذخیره")
    {
        var error = LocketTheme.Txt("", 13, LocketTheme.Red);
        var content = LocketTheme.Stack(12);
        content.Children.Add(LocketTheme.H2(title));
        foreach (var field in fields) content.Children.Add(field);
        content.Children.Add(error);
        var window = new Window
        {
            Title = title,
            Width = 460,
            MaxHeight = 760,
            SizeToContent = SizeToContent.Height,
            CanResize = false,
            Background = LocketTheme.Bg,
            FlowDirection = FlowDirection.RightToLeft,
            FontFamily = LocketTheme.Font,
            WindowStartupLocation = WindowStartupLocation.CenterOwner,
            Content = new ScrollViewer
            {
                Content = new Border { Padding = new Thickness(22), Child = content }
            }
        };
        var form = new Form { Window = window, Error = error };
        var buttons = LocketTheme.Row(10,
            LocketTheme.PrimaryBtn(saveText, () =>
            {
                var err = onSave(form);
                if (err is null) window.Close(true);
                else error.Text = err;
            }),
            LocketTheme.GhostBtn("انصراف", () => window.Close(false)));
        content.Children.Add(buttons);
        return await window.ShowDialog<bool>(owner);
    }

    public static async Task<bool> Confirm(Window owner, string title, string message,
        string confirmText = "بله، انجام شود")
    {
        var window = new Window
        {
            Title = title,
            Width = 420,
            SizeToContent = SizeToContent.Height,
            CanResize = false,
            Background = LocketTheme.Bg,
            FlowDirection = FlowDirection.RightToLeft,
            FontFamily = LocketTheme.Font,
            WindowStartupLocation = WindowStartupLocation.CenterOwner
        };
        var content = LocketTheme.Stack(14,
            LocketTheme.H2(title),
            LocketTheme.Txt(message, 14, LocketTheme.Muted),
            LocketTheme.Row(10,
                LocketTheme.DangerBtn(confirmText, () => window.Close(true)),
                LocketTheme.GhostBtn("انصراف", () => window.Close(false))));
        window.Content = new Border { Padding = new Thickness(22), Child = content };
        return await window.ShowDialog<bool>(owner);
    }

    private static string PickerValue(ComboBox combo) => combo.SelectedItem?.ToString() ?? "";

    // ---------------------------------------------------------- other assets

    public static async Task<bool> EditAsset(Window owner, AppController app, SyncRecord? existing)
    {
        var specs = AssetCatalog.AllForPicker;
        var specPicker = LocketTheme.Picker(specs.Select(s => s.TitleFa),
            existing is null ? 0 : Math.Max(0, Array.FindIndex(specs,
                s => s.Key == J.Str(existing.Payload, "assetKey"))));
        var customName = LocketTheme.Input("نام دلخواه (اختیاری)", existing is null ? "" : J.Str(existing.Payload, "customName"));
        var quantity = LocketTheme.LatinInput("مثلاً 12.5",
            existing is null ? "" : J.Double(existing.Payload, "quantity").ToString("0.####",
                System.Globalization.CultureInfo.InvariantCulture));
        var manualPrice = LocketTheme.Input("قیمت واحد دستی (تومان) — فقط برای دارایی دلخواه",
            existing is null || J.LongOrNull(existing.Payload, "manualUnitPriceRial") is null
                ? ""
                : Persian.ToPersianDigits(Money.RialToToman(
                    J.Long(existing.Payload, "manualUnitPriceRial")).ToString()));
        var unit = LocketTheme.Input("واحد", existing is null ? "" : J.Str(existing.Payload, "unitFa"));
        var note = LocketTheme.Input("یادداشت (اختیاری)", existing is null ? "" : J.Str(existing.Payload, "note"));
        return await ShowForm(owner, existing is null ? "افزودن دارایی" : "ویرایش دارایی",
            new List<Control>
            {
                LocketTheme.Field("نوع دارایی", specPicker),
                LocketTheme.Field("نام دلخواه", customName),
                LocketTheme.Field("مقدار", quantity),
                LocketTheme.Field("واحد (خالی = واحد پیش‌فرض)", unit),
                LocketTheme.Field("قیمت واحد دستی (تومان)", manualPrice),
                LocketTheme.Field("یادداشت", note)
            },
            _ =>
            {
                var spec = specs[Math.Max(0, specPicker.SelectedIndex)];
                var qty = AssetCatalog.ParseQuantityInput(quantity.Text ?? "");
                if (qty is null) return "مقدار معتبر وارد کنید.";
                long? manualRial = null;
                if ((manualPrice.Text ?? "").Trim().Length > 0)
                {
                    var toman = Money.ParseTomanInput(manualPrice.Text ?? "");
                    if (toman is null) return "قیمت دستی معتبر نیست.";
                    manualRial = Money.TomanToRial(toman.Value);
                }
                var payload = existing?.Payload ?? new JsonObject();
                payload["assetKey"] = spec.Key;
                payload["customName"] = (customName.Text ?? "").Trim();
                payload["unitFa"] = (unit.Text ?? "").Trim() is { Length: > 0 } u ? u : spec.UnitFa;
                payload["quantity"] = qty.Value;
                J.Set(payload, "manualUnitPriceRial", manualRial);
                payload["note"] = (note.Text ?? "").Trim();
                payload["createdAt"] = existing is null
                    ? AppController.NowMs() : J.Long(payload, "createdAt", AppController.NowMs());
                var record = existing ?? app.NewRecord(RecordTypes.OtherAsset, payload);
                record.Payload = payload;
                app.Mutate(record);
                return null;
            });
    }

    // ---------------------------------------------------------- bank account card details

    public static async Task<bool> EditCardDetails(Window owner, AppController app, SyncRecord account)
    {
        var p = account.Payload;
        var displayName = LocketTheme.Input("نام نمایشی", J.Str(p, "displayName"));
        var card = LocketTheme.LatinInput("6104 3312 3456 1232", BankCardInfo.GroupCard(J.Str(p, "cardNumber")));
        var accountNumber = LocketTheme.LatinInput("شماره حساب", J.Str(p, "accountNumber"));
        var iban = LocketTheme.LatinInput("IR…", BankCardInfo.GroupIban(J.Str(p, "iban")));
        var expiry = LocketTheme.LatinInput("0807", J.Str(p, "expiry"));
        var cvv = LocketTheme.LatinInput("123", J.Str(p, "cvv2"));
        var include = new CheckBox
        {
            Content = "در مجموع موجودی حساب شود",
            IsChecked = J.Bool(p, "includeInTotal", true),
            FontFamily = LocketTheme.Font
        };
        var hidden = new CheckBox
        {
            Content = "پنهان باشد",
            IsChecked = J.Bool(p, "hidden"),
            FontFamily = LocketTheme.Font
        };
        return await ShowForm(owner, "مشخصات کارت و حساب",
            new List<Control>
            {
                LocketTheme.Field("نام نمایشی", displayName),
                LocketTheme.Field("شماره کارت (۱۶ رقم)", card),
                LocketTheme.Field("شماره حساب", accountNumber),
                LocketTheme.Field("شماره شبا", iban),
                LocketTheme.Field("تاریخ انقضا (سال/ماه، مثلاً 0807)", expiry),
                LocketTheme.Field("CVV2", cvv),
                include, hidden
            },
            _ =>
            {
                var cardDigits = BankCardInfo.Digits(card.Text ?? "", 16);
                var ibanDigits = BankCardInfo.IbanDigits(iban.Text ?? "");
                var expiryDigits = BankCardInfo.Digits(expiry.Text ?? "", 4);
                var cvvDigits = BankCardInfo.Digits(cvv.Text ?? "", 4);
                var err = BankCardInfo.CardError(cardDigits) ?? BankCardInfo.IbanError(ibanDigits) ??
                          BankCardInfo.ExpiryError(expiryDigits) ?? BankCardInfo.CvvError(cvvDigits);
                if (err is not null) return err;
                p["displayName"] = (displayName.Text ?? "").Trim() is { Length: > 0 } n
                    ? n : J.Str(p, "displayName");
                p["cardNumber"] = cardDigits;
                p["accountNumber"] = BankCardInfo.AccountNumber(accountNumber.Text ?? "");
                p["iban"] = ibanDigits;
                p["expiry"] = expiryDigits;
                p["cvv2"] = cvvDigits;
                p["includeInTotal"] = include.IsChecked == true;
                p["hidden"] = hidden.IsChecked == true;
                if (cardDigits.Length == 16) p["maskedTail"] = cardDigits[^4..];
                app.Mutate(account);
                return null;
            });
    }

    // ---------------------------------------------------------- transaction category/reason

    public static async Task<bool> EditTransaction(Window owner, AppController app, SyncRecord tx)
    {
        var direction = J.Str(tx.Payload, "direction");
        var categories = Categories.ForDirection(app.Store.ActiveOfType(RecordTypes.Category), direction);
        var noneLabel = "بدون دسته‌بندی";
        var labels = new List<string> { noneLabel };
        labels.AddRange(categories.Select(c => J.Str(c.Payload, "nameFa")));
        var currentId = J.StrOrNull(tx.Payload, "categoryId");
        var selected = currentId is null ? 0
            : Math.Max(0, categories.FindIndex(c => c.Id == currentId) + 1);
        var picker = LocketTheme.Picker(labels, selected);
        var reason = LocketTheme.Input("دلیل / توضیح", J.Str(tx.Payload, "reason"));
        var merchant = LocketTheme.Input("طرف معامله", J.Str(tx.Payload, "merchantOrCounterparty"));
        return await ShowForm(owner, "دسته‌بندی و دلیل تراکنش",
            new List<Control>
            {
                LocketTheme.MutedTxt($"{J.Str(tx.Payload, "merchantOrCounterparty")} — " +
                               Money.FormatTomanFromRial(J.Long(tx.Payload, "amountRial"))),
                LocketTheme.Field("دسته‌بندی", picker),
                LocketTheme.Field("دلیل", reason),
                LocketTheme.Field("طرف معامله", merchant)
            },
            _ =>
            {
                var idx = picker.SelectedIndex;
                J.Set(tx.Payload, "categoryId", idx <= 0 ? null : categories[idx - 1].Id);
                tx.Payload["reason"] = (reason.Text ?? "").Trim();
                tx.Payload["merchantOrCounterparty"] = (merchant.Text ?? "").Trim();
                app.Mutate(tx);
                return null;
            });
    }

    // ---------------------------------------------------------- notes

    public static async Task<bool> EditNote(Window owner, AppController app, SyncRecord? existing)
    {
        var isChecklist = existing is not null && J.Str(existing.Payload, "noteType") == "CHECKLIST";
        var title = LocketTheme.Input("عنوان", existing is null ? "" : J.Str(existing.Payload, "title"));
        var typePicker = LocketTheme.Picker(new[] { "یادداشت", "چک‌لیست" }, isChecklist ? 1 : 0);
        var bodyText = "";
        if (existing is not null)
        {
            var plain = app.DecryptNoteBody(existing);
            if (plain is null)
            {
                await Confirm(owner, "یادداشت خوانا نیست",
                    "بدنه این یادداشت با کلید فعلی رمزگشایی نمی‌شود؛ برای جلوگیری از از بین رفتن داده، ویرایش آن ممکن نیست.",
                    "باشه");
                return false;
            }
            bodyText = isChecklist ? ChecklistToLines(plain) : plain;
        }
        var body = LocketTheme.Input(isChecklist ? "هر خط یک مورد؛ [x] یعنی انجام‌شده" : "متن یادداشت",
            bodyText, multiline: true);
        return await ShowForm(owner, existing is null ? "یادداشت جدید" : "ویرایش یادداشت",
            new List<Control>
            {
                LocketTheme.Field("عنوان", title),
                LocketTheme.Field("نوع", typePicker),
                LocketTheme.Field("متن (برای چک‌لیست هر خط یک مورد، [x] = انجام‌شده)", body)
            },
            _ =>
            {
                var checklist = typePicker.SelectedIndex == 1;
                var payloadText = checklist ? LinesToChecklist(body.Text ?? "") : body.Text ?? "";
                var enc = app.EncryptWithDek(payloadText);
                var payload = existing?.Payload ?? new JsonObject();
                payload["title"] = (title.Text ?? "").Trim() is { Length: > 0 } t
                    ? t : checklist ? "چک‌لیست بدون عنوان" : "یادداشت بدون عنوان";
                payload["noteType"] = checklist ? "CHECKLIST" : "NOTE";
                payload["bodyEncrypted"] = enc.Ct;
                payload["bodyIv"] = enc.Iv;
                if (existing is null)
                {
                    payload["pinned"] = false;
                    payload["archived"] = false;
                    payload["trashed"] = false;
                    payload["createdAt"] = AppController.NowMs();
                }
                var record = existing ?? app.NewRecord(RecordTypes.Note, payload);
                record.Payload = payload;
                app.Mutate(record);
                return null;
            });
    }

    private static string ChecklistToLines(string json)
    {
        try
        {
            var arr = JsonNode.Parse(json) as JsonArray;
            if (arr is null) return "";
            return string.Join("\n", arr.OfType<JsonObject>().Select(o =>
                (J.Bool(o, "checked") ? "[x] " : "") + J.Str(o, "text")));
        }
        catch
        {
            return "";
        }
    }

    private static string LinesToChecklist(string lines)
    {
        var arr = new JsonArray();
        foreach (var rawLine in lines.Split('\n'))
        {
            var line = rawLine.Trim();
            if (line.Length == 0) continue;
            var isChecked = line.StartsWith("[x]", StringComparison.OrdinalIgnoreCase);
            var text = isChecked ? line[3..].Trim() : line;
            if (text.Length == 0) continue;
            arr.Add(new JsonObject
            {
                ["id"] = Guid.NewGuid().ToString(),
                ["text"] = text,
                ["checked"] = isChecked
            });
        }
        return arr.ToJsonString();
    }

    // ---------------------------------------------------------- reminders

    public static async Task<bool> EditReminder(Window owner, AppController app, SyncRecord? existing)
    {
        var today = Jalali.Today();
        var p = existing?.Payload;
        var title = LocketTheme.Input("عنوان یادآور", p is null ? "" : J.Str(p, "title"));
        var kinds = NotebookLabels.ReminderKinds;
        var kindPicker = LocketTheme.Picker(kinds.Select(k => k.LabelFa),
            p is null ? kinds.Length - 1
                : Math.Max(0, Array.FindIndex(kinds, k => k.Id == J.Str(p, "reminderType"))));
        var year = LocketTheme.LatinInput("1405", Persian.ToLatinDigits(
            (p is null ? today.Year : J.Int(p, "targetJalaliYear", today.Year)).ToString()));
        var month = LocketTheme.LatinInput("10", (p is null ? today.Month : J.Int(p, "targetJalaliMonth", today.Month)).ToString());
        var day = LocketTheme.LatinInput("9", (p is null ? today.Day : J.Int(p, "targetJalaliDay", today.Day)).ToString());
        var hour = LocketTheme.LatinInput("9", (p is null ? 9 : J.Int(p, "hourOfDay", 9)).ToString());
        var minute = LocketTheme.LatinInput("0", (p is null ? 0 : J.Int(p, "minuteOfHour")).ToString());
        var recurrences = NotebookLabels.Recurrences;
        var recurrencePicker = LocketTheme.Picker(recurrences.Select(r => r.LabelFa),
            p is null ? 0 : Math.Max(0, Array.FindIndex(recurrences, r => r.Id == J.Str(p, "recurrence"))));
        var customDays = LocketTheme.LatinInput("مثلاً ۱۰", (p is null ? 0 : J.Int(p, "customIntervalDays")).ToString());
        var advance = LocketTheme.LatinInput("دقیقه", (p is null ? 0 : J.Int(p, "advanceNoticeMinutes")).ToString());
        var amount = LocketTheme.Input("مبلغ (تومان، اختیاری)",
            p is null || J.LongOrNull(p, "amountRial") is null
                ? "" : Persian.ToPersianDigits(Money.RialToToman(J.Long(p, "amountRial")).ToString()));
        var notes = LocketTheme.Input("یادداشت (اختیاری)", p is null ? "" : J.Str(p, "notes"));
        var dateRow = LocketTheme.Row(8,
            LocketTheme.Field("روز", day), LocketTheme.Field("ماه", month), LocketTheme.Field("سال جلالی", year));
        var timeRow = LocketTheme.Row(8,
            LocketTheme.Field("دقیقه", minute), LocketTheme.Field("ساعت", hour));
        return await ShowForm(owner, existing is null ? "یادآور جدید" : "ویرایش یادآور",
            new List<Control>
            {
                LocketTheme.Field("عنوان", title),
                LocketTheme.Field("نوع", kindPicker),
                dateRow, timeRow,
                LocketTheme.Field("تکرار", recurrencePicker),
                LocketTheme.Field("فاصله سفارشی (روز)", customDays),
                LocketTheme.Field("اعلان زودتر (دقیقه)", advance),
                LocketTheme.Field("مبلغ (تومان)", amount),
                LocketTheme.Field("یادداشت", notes)
            },
            _ =>
            {
                if ((title.Text ?? "").Trim().Length == 0) return "عنوان یادآور را وارد کنید.";
                int Parse(TextBox box, int fallback) =>
                    int.TryParse(Persian.ToLatinDigits(box.Text ?? ""), out var v) ? v : fallback;
                var y = Parse(year, today.Year);
                var m = Parse(month, today.Month);
                var d = Parse(day, today.Day);
                if (!Jalali.IsValid(y, m, d)) return "تاریخ جلالی معتبر نیست.";
                var h = Math.Clamp(Parse(hour, 9), 0, 23);
                var min = Math.Clamp(Parse(minute, 0), 0, 59);
                var recurrence = recurrences[Math.Max(0, recurrencePicker.SelectedIndex)].Id;
                var custom = Math.Max(0, Parse(customDays, 0));
                if (recurrence == "CUSTOM_DAYS" && custom <= 0)
                    return "فاصله سفارشی باید بیشتر از صفر باشد.";
                long? amountRial = null;
                if ((amount.Text ?? "").Trim().Length > 0)
                {
                    var toman = Money.ParseTomanInput(amount.Text ?? "");
                    if (toman is null) return "مبلغ معتبر نیست.";
                    amountRial = Money.TomanToRial(toman.Value);
                }
                var payload = existing?.Payload ?? new JsonObject();
                payload["title"] = (title.Text ?? "").Trim();
                payload["reminderType"] = kinds[Math.Max(0, kindPicker.SelectedIndex)].Id;
                payload["notes"] = (notes.Text ?? "").Trim();
                J.Set(payload, "amountRial", amountRial);
                payload["targetJalaliYear"] = y;
                payload["targetJalaliMonth"] = m;
                payload["targetJalaliDay"] = d;
                payload["anchorDay"] = d;
                payload["hourOfDay"] = h;
                payload["minuteOfHour"] = min;
                payload["recurrence"] = recurrence;
                payload["customIntervalDays"] = custom;
                payload["advanceNoticeMinutes"] = Math.Max(0, Parse(advance, 0));
                payload["nextTriggerAt"] = NotebookLabels.ReminderTriggerAt(payload);
                payload["completed"] = false;
                if (existing is null) payload["createdAt"] = AppController.NowMs();
                var record = existing ?? app.NewRecord(RecordTypes.Reminder, payload);
                record.Payload = payload;
                app.Mutate(record);
                return null;
            });
    }

    // ---------------------------------------------------------- debts

    public static async Task<bool> EditDebt(Window owner, AppController app, SyncRecord? existing)
    {
        var today = Jalali.Today();
        var p = existing?.Payload;
        var kinds = NotebookLabels.DebtKinds;
        var kindPicker = LocketTheme.Picker(kinds.Select(k => k.LabelFa),
            p is null ? 0 : Math.Max(0, Array.FindIndex(kinds, k => k.Id == J.Str(p, "itemKind"))));
        var directions = NotebookLabels.DebtDirections;
        var directionPicker = LocketTheme.Picker(directions.Select(d => d.LabelFa),
            p is null ? 0 : Math.Max(0, Array.FindIndex(directions, d => d.Id == J.Str(p, "direction"))));
        var person = LocketTheme.Input("نام شخص", p is null ? "" : J.Str(p, "personName"));
        var title = LocketTheme.Input("عنوان", p is null ? "" : J.Str(p, "title"));
        var total = LocketTheme.Input("مبلغ کل (تومان)",
            p is null ? "" : Persian.ToPersianDigits(Money.RialToToman(J.Long(p, "totalAmountRial")).ToString()));
        var year = LocketTheme.LatinInput("1405", (p is null ? today.Year : J.Int(p, "dueJalaliYear", today.Year)).ToString());
        var month = LocketTheme.LatinInput("10", (p is null ? today.Month : J.Int(p, "dueJalaliMonth", today.Month)).ToString());
        var day = LocketTheme.LatinInput("9", (p is null ? today.Day : J.Int(p, "dueJalaliDay", today.Day)).ToString());
        var note = LocketTheme.Input("یادداشت (اختیاری)", p is null ? "" : J.Str(p, "note"));
        var dateRow = LocketTheme.Row(8,
            LocketTheme.Field("روز", day), LocketTheme.Field("ماه", month), LocketTheme.Field("سال جلالی سررسید", year));
        return await ShowForm(owner, existing is null ? "بدهی / چک جدید" : "ویرایش بدهی / چک",
            new List<Control>
            {
                LocketTheme.Field("نوع", kindPicker),
                LocketTheme.Field("جهت", directionPicker),
                LocketTheme.Field("نام شخص", person),
                LocketTheme.Field("عنوان", title),
                LocketTheme.Field("مبلغ کل (تومان)", total),
                dateRow,
                LocketTheme.Field("یادداشت", note)
            },
            _ =>
            {
                if ((person.Text ?? "").Trim().Length == 0) return "نام شخص را وارد کنید.";
                var toman = Money.ParseTomanInput(total.Text ?? "");
                if (toman is null || toman <= 0) return "مبلغ کل معتبر وارد کنید.";
                int Parse(TextBox box, int fallback) =>
                    int.TryParse(Persian.ToLatinDigits(box.Text ?? ""), out var v) ? v : fallback;
                var y = Parse(year, today.Year);
                var m = Parse(month, today.Month);
                var d = Parse(day, today.Day);
                if (!Jalali.IsValid(y, m, d)) return "تاریخ سررسید معتبر نیست.";
                var kind = kinds[Math.Max(0, kindPicker.SelectedIndex)].Id;
                var payload = existing?.Payload ?? new JsonObject();
                payload["itemKind"] = kind;
                payload["direction"] = directions[Math.Max(0, directionPicker.SelectedIndex)].Id;
                payload["personName"] = (person.Text ?? "").Trim();
                payload["title"] = (title.Text ?? "").Trim();
                payload["totalAmountRial"] = Money.TomanToRial(toman.Value);
                payload["dueJalaliYear"] = y;
                payload["dueJalaliMonth"] = m;
                payload["dueJalaliDay"] = d;
                payload["note"] = (note.Text ?? "").Trim();
                if (existing is null)
                {
                    payload["paidAmountRial"] = 0L;
                    payload["status"] = kind == "CHECK" ? "PENDING" : "OPEN";
                    payload["installmentScheduleJson"] = "[]";
                    payload["createdAt"] = AppController.NowMs();
                }
                var record = existing ?? app.NewRecord(RecordTypes.Debt, payload);
                record.Payload = payload;
                app.Mutate(record);
                return null;
            });
    }

    public static async Task<bool> RecordDebtPayment(Window owner, AppController app, SyncRecord debt)
    {
        var remaining = J.Long(debt.Payload, "totalAmountRial") - J.Long(debt.Payload, "paidAmountRial");
        var amount = LocketTheme.Input("مبلغ پرداخت (تومان)",
            Persian.ToPersianDigits(Money.RialToToman(Math.Max(0, remaining)).ToString()));
        var note = LocketTheme.Input("یادداشت (اختیاری)");
        return await ShowForm(owner, "ثبت پرداخت",
            new List<Control>
            {
                LocketTheme.MutedTxt($"مانده: {Money.FormatTomanFromRial(remaining, app.Store.HideAmounts)}"),
                LocketTheme.Field("مبلغ (تومان)", amount),
                LocketTheme.Field("یادداشت", note)
            },
            _ =>
            {
                var toman = Money.ParseTomanInput(amount.Text ?? "");
                if (toman is null || toman <= 0) return "مبلغ پرداخت معتبر وارد کنید.";
                var now = AppController.NowMs();
                var payment = app.NewRecord(RecordTypes.DebtPayment, new JsonObject
                {
                    ["debtId"] = debt.Id,
                    ["amountRial"] = Money.TomanToRial(toman.Value),
                    ["sourceKind"] = "CASH",
                    ["paidAt"] = now,
                    ["note"] = (note.Text ?? "").Trim(),
                    ["undone"] = false,
                    ["createdAt"] = now
                });
                app.Mutate(payment);
                ReconcileDebt(app, debt);
                return null;
            }, saveText: "ثبت پرداخت");
    }

    /// <summary>Recomputes paidAmount/status from active payments (Android reconcileDebtFromPayments).</summary>
    public static void ReconcileDebt(AppController app, SyncRecord debt)
    {
        var payments = app.Store.ActiveOfType(RecordTypes.DebtPayment)
            .Where(pay => J.Str(pay.Payload, "debtId") == debt.Id && !J.Bool(pay.Payload, "undone"))
            .ToList();
        var activePaid = payments.Sum(pay => J.Long(pay.Payload, "amountRial"));
        var status = J.Str(debt.Payload, "status", "OPEN");
        var isCheck = J.Str(debt.Payload, "itemKind") == "CHECK";
        var newStatus = isCheck && status is "RETURNED" or "BOUNCED" ? status
            : activePaid >= J.Long(debt.Payload, "totalAmountRial") ? isCheck ? "CLEARED" : "SETTLED"
            : status is "SETTLED" or "CLEARED" ? isCheck ? "PENDING" : "OPEN"
            : status;
        debt.Payload["paidAmountRial"] = activePaid;
        debt.Payload["status"] = newStatus;
        app.Mutate(debt);
    }

    // ---------------------------------------------------------- vault

    /// <param name="parentChoices"> (label, parentId) choices; first is the default.</param>
    public static async Task<bool> EditVaultItem(Window owner, AppController app, SyncRecord? existing,
        string defaultKind, List<(string Label, string ParentId)> parentChoices)
    {
        var existingKind = existing is null ? defaultKind : J.Str(existing.Payload, "itemKind");
        // Simplified Vault model: no new "LOGIN" linked sites, while legacy LOGIN rows stay editable.
        var kinds = existingKind == "LOGIN"
            ? new[] { "EMAIL", "TOKEN", "TOTP", "LOGIN" }
            : new[] { "EMAIL", "TOKEN", "TOTP" };
        var kindPicker = LocketTheme.Picker(kinds.Select(VaultHierarchy.KindFa),
            Math.Max(0, Array.IndexOf(kinds, existingKind)));
        var title = LocketTheme.Input("عنوان", existing is null ? "" : J.Str(existing.Payload, "title"));
        var username = LocketTheme.LatinInput("نام کاربری / ایمیل",
            existing is null ? "" : J.Str(existing.Payload, "usernameOrLabel"));
        var website = LocketTheme.LatinInput("example.com",
            existing is null ? "" : J.Str(existing.Payload, "websiteOrApp"));
        var secretText = "";
        var notesText = "";
        if (existing is not null)
        {
            var (secret, notes, _) = app.DecryptVaultItem(existing);
            if (secret is null || notes is null)
            {
                await Confirm(owner, "مورد خوانا نیست",
                    "رمز این مورد با کلید فعلی رمزگشایی نمی‌شود؛ ویرایش آن ممکن نیست.", "باشه");
                return false;
            }
            secretText = secret;
            notesText = notes;
        }
        var secretBox = LocketTheme.LatinInput("رمز / کلید", secretText, password: true);
        var notesBox = LocketTheme.Input("یادداشت امن (اختیاری)", notesText, multiline: true);
        var parentPicker = LocketTheme.Picker(parentChoices.Select(c => c.Label),
            existing is null ? 0
                : Math.Max(0, parentChoices.FindIndex(c =>
                    c.ParentId == J.Str(existing.Payload, "parentId"))));
        var favorite = new CheckBox
        {
            Content = "نشان‌شده (علاقه‌مندی)",
            IsChecked = existing is not null && J.Bool(existing.Payload, "favorite"),
            FontFamily = LocketTheme.Font
        };
        return await ShowForm(owner, existing is null ? "مورد امن جدید" : "ویرایش مورد امن",
            new List<Control>
            {
                LocketTheme.Field("نوع", kindPicker),
                LocketTheme.Field("عنوان", title),
                LocketTheme.Field("نام کاربری / نشانی ایمیل", username),
                LocketTheme.Field("سایت / برنامه (اختیاری)", website),
                LocketTheme.Field("رمز / کلید (برای TOTP کلید Base32)", secretBox),
                LocketTheme.Field("یادداشت امن", notesBox),
                LocketTheme.Field("زیرمجموعهٔ ایمیل", parentPicker),
                favorite
            },
            _ =>
            {
                var kind = kinds[Math.Max(0, kindPicker.SelectedIndex)];
                var isEmail = kind == "EMAIL";
                var user = isEmail
                    ? VaultHierarchy.NormalizeEmail(username.Text ?? "")
                    : (username.Text ?? "").Trim();
                if (isEmail && !VaultHierarchy.IsValidEmail(user))
                    return "نشانی ایمیل معتبر وارد کنید.";
                var titleText = (title.Text ?? "").Trim();
                if (!isEmail && titleText.Length == 0) return "عنوان مورد را وارد کنید.";
                var secret = secretBox.Text ?? "";
                if (!isEmail && secret.Length == 0) return "مقدار رمز یا کلید نمی‌تواند خالی باشد.";
                if (kind == "TOTP" && Totp.DecodeBase32(secret) is null)
                    return "کلید TOTP باید در قالب Base32 معتبر باشد.";
                if (kind == "TOTP" && !Totp.IsSecretLongEnough(secret))
                    return "کلید TOTP بیش از حد کوتاه است (حداقل ۱۶ نویسه Base32).";
                var site = (website.Text ?? "").Trim();
                if (isEmail && site.Length == 0) site = VaultHierarchy.EmailDomain(user);
                var parentId = isEmail ? ""
                    : parentChoices[Math.Max(0, parentPicker.SelectedIndex)].ParentId;
                var encSecret = app.EncryptWithDek(secret);
                var encNotes = app.EncryptWithDek((notesBox.Text ?? "").Trim());
                var payload = existing?.Payload ?? new JsonObject();
                payload["itemKind"] = kind;
                payload["title"] = isEmail && titleText.Length == 0 ? user : titleText;
                payload["usernameOrLabel"] = user;
                payload["websiteOrApp"] = site;
                payload["secretEncrypted"] = encSecret.Ct;
                payload["secretIv"] = encSecret.Iv;
                if (kind == "TOTP" && existing is null)
                {
                    var meta = app.EncryptWithDek(new JsonObject
                    {
                        ["algorithm"] = "SHA1", ["digits"] = 6, ["period"] = 30, ["issuer"] = site
                    }.ToJsonString());
                    payload["totpMetaEncrypted"] = meta.Ct;
                    payload["totpMetaIv"] = meta.Iv;
                }
                else if (kind != "TOTP")
                {
                    payload["totpMetaEncrypted"] = "";
                    payload["totpMetaIv"] = "";
                }
                payload["notesEncrypted"] = encNotes.Ct;
                payload["notesIv"] = encNotes.Iv;
                payload["favorite"] = favorite.IsChecked == true;
                payload["parentId"] = parentId;
                if (existing is null)
                {
                    payload["trashed"] = false;
                    payload["createdAt"] = AppController.NowMs();
                }
                var record = existing ?? app.NewRecord(RecordTypes.VaultItem, payload,
                    isEmail ? VaultHierarchy.DeterministicEmailId(app.Store.AccountId, user) : null);
                record.Payload = payload;
                app.Mutate(record);
                return null;
            });
    }

    // ---------------------------------------------------------- device sessions

    public static async Task<bool> RenameDevice(Window owner, AppController app, DeviceSession device)
    {
        var nameBox = LocketTheme.Input("نام دستگاه", device.DeviceName);
        var error = LocketTheme.Txt("", 13, LocketTheme.Red);
        var window = new Window
        {
            Title = "تغییر نام دستگاه",
            Width = 420,
            SizeToContent = SizeToContent.Height,
            CanResize = false,
            Background = LocketTheme.Bg,
            FlowDirection = FlowDirection.RightToLeft,
            FontFamily = LocketTheme.Font,
            WindowStartupLocation = WindowStartupLocation.CenterOwner
        };
        var content = LocketTheme.Stack(12,
            LocketTheme.H2("تغییر نام دستگاه"),
            LocketTheme.Field("نام جدید", nameBox),
            error,
            LocketTheme.Row(10,
                LocketTheme.PrimaryBtn("ذخیره", async () =>
                {
                    var clean = (nameBox.Text ?? "").Trim();
                    if (clean.Length == 0) { error.Text = "نام دستگاه نمی‌تواند خالی باشد."; return; }
                    var err = await app.RenameDeviceAsync(device.Id, clean);
                    if (err is null) window.Close(true);
                    else error.Text = err;
                }),
                LocketTheme.GhostBtn("انصراف", () => window.Close(false))));
        window.Content = new Border { Padding = new Thickness(22), Child = content };
        return await window.ShowDialog<bool>(owner);
    }
}
