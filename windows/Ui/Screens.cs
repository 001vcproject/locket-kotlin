using System.Text.Json.Nodes;
using Avalonia;
using Avalonia.Controls;
using Avalonia.Layout;
using Avalonia.Media;
using Locket.Core;

namespace Locket.Ui;

public partial class MainWindow
{
    private bool HideAmounts => _app.Store.HideAmounts;

    // ------------------------------------------------------------ home

    private Control BuildHome()
    {
        var bankTotal = _app.TotalBankBalanceRial();
        var assetsTotal = _app.TotalOtherAssetsRial();
        var today = Jalali.Today();

        var hero = new Border
        {
            CornerRadius = new CornerRadius(20),
            Padding = new Thickness(24),
            Background = new LinearGradientBrush
            {
                StartPoint = new RelativePoint(0, 0, RelativeUnit.Relative),
                EndPoint = new RelativePoint(1, 1, RelativeUnit.Relative),
                GradientStops =
                {
                    new GradientStop(Color.Parse("#1D4ED8"), 0),
                    new GradientStop(Color.Parse("#172554"), 1)
                }
            },
            Child = LocketTheme.Stack(8,
                LocketTheme.Txt("مجموع دارایی", 14, LocketTheme.Brush("#BFDBFE"), FontWeight.SemiBold),
                LocketTheme.Txt(LocketTheme.Money(bankTotal + assetsTotal, HideAmounts), 32, Brushes.White, FontWeight.Bold),
                LocketTheme.Row(18,
                    LocketTheme.Txt($"حساب‌های بانکی: {LocketTheme.Money(bankTotal, HideAmounts)}", 13.5, LocketTheme.Brush("#DBEAFE")),
                    LocketTheme.Txt($"دارایی‌های دیگر: {LocketTheme.Money(assetsTotal, HideAmounts)}", 13.5, LocketTheme.Brush("#DBEAFE"))),
                LocketTheme.Txt($"{Jalali.WeekdayName(today)}، {today.FormatLong()}", 12.5, LocketTheme.Brush("#93C5FD")))
        };

        var ratesCard = BuildRatesCard(compact: true);

        var upcoming = _app.Store.ActiveOfType(RecordTypes.Reminder)
            .Where(r => !J.Bool(r.Payload, "completed"))
            .OrderBy(r => J.Long(r.Payload, "nextTriggerAt"))
            .Take(5).ToList();
        var remindersStack = LocketTheme.Stack(10, LocketTheme.H2("یادآورهای پیش رو"));
        if (upcoming.Count == 0) remindersStack.Children.Add(LocketTheme.MutedTxt("یادآوری در پیش نیست."));
        foreach (var reminder in upcoming)
        {
            var trigger = J.Long(reminder.Payload, "nextTriggerAt");
            remindersStack.Children.Add(LocketTheme.Row(10,
                LocketTheme.Chip(Jalali.RelativeDayLabel(trigger)),
                LocketTheme.Txt(J.Str(reminder.Payload, "title"), 14, LocketTheme.Text, FontWeight.SemiBold),
                LocketTheme.MutedTxt(Jalali.FormatDateTime(trigger))));
        }

        var recentTx = _app.Store.ActiveOfType(RecordTypes.BankTransaction)
            .OrderByDescending(t => J.Long(t.Payload, "occurredAt")).Take(5).ToList();
        var txStack = LocketTheme.Stack(10, LocketTheme.H2("تراکنش‌های اخیر"));
        if (recentTx.Count == 0) txStack.Children.Add(LocketTheme.MutedTxt("هنوز تراکنشی همگام نشده است."));
        foreach (var tx in recentTx) txStack.Children.Add(TxRow(tx, compact: true));

        var openDebts = _app.Store.ActiveOfType(RecordTypes.Debt)
            .Where(d => NotebookLabels.EffectiveDebtStatus(d.Payload) is "OPEN" or "PENDING" or "OVERDUE" or "BOUNCED")
            .ToList();
        var owedToMe = openDebts.Where(d => J.Str(d.Payload, "direction") is "OWED_TO_ME" or "CHECK_RECEIVED")
            .Sum(d => J.Long(d.Payload, "totalAmountRial") - J.Long(d.Payload, "paidAmountRial"));
        var iOwe = openDebts.Where(d => J.Str(d.Payload, "direction") is "I_OWE" or "CHECK_ISSUED")
            .Sum(d => J.Long(d.Payload, "totalAmountRial") - J.Long(d.Payload, "paidAmountRial"));
        var debtsCard = LocketTheme.Card(LocketTheme.Stack(10,
            LocketTheme.H2("بدهی و طلب"),
            LocketTheme.Row(18,
                LocketTheme.Txt($"طلب من: {LocketTheme.Money(owedToMe, HideAmounts)}", 14, LocketTheme.Green, FontWeight.SemiBold),
                LocketTheme.Txt($"بدهی من: {LocketTheme.Money(iOwe, HideAmounts)}", 14, LocketTheme.Red, FontWeight.SemiBold))));

        return LocketTheme.Stack(18,
            LocketTheme.H1("خانه"),
            hero,
            ratesCard,
            LocketTheme.Card(remindersStack),
            debtsCard,
            LocketTheme.Card(txStack));
    }

    private Control BuildRatesCard(bool compact)
    {
        var stack = LocketTheme.Stack(12);
        var header = LocketTheme.Row(10, LocketTheme.H2("نرخ روز"));
        var fetchedAt = _app.Store.Rates.Values.Select(r => r.FetchedAt).DefaultIfEmpty(0).Max();
        if (fetchedAt > 0)
            header.Children.Add(LocketTheme.MutedTxt($"آخرین به‌روزرسانی: {Jalali.FormatDateTime(fetchedAt)}"));
        header.Children.Add(LocketTheme.SmallBtn("به‌روزرسانی نرخ‌ها", async () =>
        {
            await _app.RefreshRatesAsync();
            RenderMain();
        }));
        stack.Children.Add(header);
        var specs = compact
            ? AssetCatalog.HomeRateKeys.Select(AssetCatalog.ByKey).ToList()
            : AssetCatalog.Tracked.ToList();
        var grid = new Grid { FlowDirection = FlowDirection.RightToLeft };
        grid.ColumnDefinitions = new ColumnDefinitions("*,*,*");
        var rowIndex = 0;
        for (var i = 0; i < specs.Count; i += 3)
        {
            grid.RowDefinitions.Add(new RowDefinition(GridLength.Auto));
            for (var col = 0; col < 3 && i + col < specs.Count; col++)
            {
                var spec = specs[i + col];
                var rate = _app.Store.Rates.GetValueOrDefault(spec.Key);
                var changeText = rate?.ChangePercent is { } pct
                    ? $"{(pct > 0 ? "+" : "")}{Persian.ToPersianDigits(pct.ToString("0.00", System.Globalization.CultureInfo.InvariantCulture))}٪"
                    : "—";
                var cell = new Border
                {
                    Background = LocketTheme.ChipBg,
                    CornerRadius = new CornerRadius(12),
                    Padding = new Thickness(12),
                    Margin = new Thickness(4),
                    Child = LocketTheme.Stack(4,
                        LocketTheme.Row(8, LocketTheme.Dot(spec.ColorHex), LocketTheme.Txt(spec.TitleFa, 13, LocketTheme.Muted, FontWeight.SemiBold)),
                        LocketTheme.Txt(rate is null ? "—" : LocketTheme.Money(rate.PriceRial, HideAmounts), 16, LocketTheme.Text, FontWeight.Bold),
                        LocketTheme.Txt(changeText, 12,
                            rate?.ChangeDirection == "DOWN" ? LocketTheme.Red : LocketTheme.Green, FontWeight.SemiBold))
                };
                Grid.SetRow(cell, rowIndex);
                Grid.SetColumn(cell, col);
                grid.Children.Add(cell);
            }
            rowIndex++;
        }
        stack.Children.Add(grid);
        if (_app.Store.Rates.Count == 0)
            stack.Children.Add(LocketTheme.MutedTxt("نرخ‌ها هنوز دریافت نشده‌اند؛ اتصال اینترنت را بررسی کنید."));
        return LocketTheme.Card(stack);
    }

    private Control TxRow(SyncRecord tx, bool compact = false)
    {
        var direction = J.Str(tx.Payload, "direction");
        var amount = J.Long(tx.Payload, "amountRial");
        var signed = direction == "OUT" ? -amount : amount;
        var categoryId = J.StrOrNull(tx.Payload, "categoryId");
        var category = categoryId is null ? null
            : _app.Store.Find(RecordTypes.Category, categoryId);
        var bank = Banks.ById(J.Str(tx.Payload, "bankId"));
        var main = LocketTheme.Stack(3,
            LocketTheme.Row(8,
                LocketTheme.Dot(bank.ColorHex, 10),
                LocketTheme.Txt(J.Str(tx.Payload, "merchantOrCounterparty") is { Length: > 0 } m ? m : bank.NameFa,
                    14, LocketTheme.Text, FontWeight.SemiBold),
                category is null
                    ? LocketTheme.Chip("بدون دسته‌بندی")
                    : LocketTheme.Chip(J.Str(category.Payload, "nameFa"))),
            LocketTheme.MutedTxt($"{bank.NameFa} • {Jalali.FormatDateTime(J.Long(tx.Payload, "occurredAt"))}" +
                           (J.Str(tx.Payload, "reason").Length > 0 ? $" • {J.Str(tx.Payload, "reason")}" : "")));
        var amountText = LocketTheme.Txt(
            LocketTheme.Money(signed, HideAmounts, showSign: true), 15,
            direction == "OUT" ? LocketTheme.Red : LocketTheme.Green, FontWeight.Bold);
        var row = new Grid { FlowDirection = FlowDirection.RightToLeft, ColumnDefinitions = new ColumnDefinitions("*,Auto") };
        Grid.SetColumn(main, 0);
        Grid.SetColumn(amountText, 1);
        row.Children.Add(main);
        row.Children.Add(amountText);
        if (compact) return row;
        var border = new Border
        {
            Background = LocketTheme.CardBg,
            BorderBrush = LocketTheme.Border,
            BorderThickness = new Thickness(1),
            CornerRadius = new CornerRadius(14),
            Padding = new Thickness(14),
            Child = row,
            Cursor = new Avalonia.Input.Cursor(Avalonia.Input.StandardCursorType.Hand)
        };
        border.PointerPressed += async (_, _) =>
            await WithDialog(() => Dialogs.EditTransaction(this, _app, tx));
        return border;
    }

    // ------------------------------------------------------------ accounting

    private Control BuildAccounting()
    {
        var tabs = SubTabs(new[]
        {
            ("accounts", "حساب‌ها"), ("transactions", "تراکنش‌ها"),
            ("assets", "دارایی‌های دیگر"), ("rates", "نرخ روز")
        }, _accountingTab, id =>
        {
            _accountingTab = id;
            RenderMain();
        });
        Control body = _accountingTab switch
        {
            "transactions" => BuildTransactions(),
            "assets" => BuildAssets(),
            "rates" => BuildRatesCard(compact: false),
            _ => BuildAccounts()
        };
        return LocketTheme.Stack(18, LocketTheme.H1("حسابداری"), tabs, body);
    }

    private Control BuildAccounts()
    {
        var accounts = _app.Store.ActiveOfType(RecordTypes.BankAccount)
            .OrderByDescending(a => J.Long(a.Payload, "latestBalanceRial")).ToList();
        var stack = LocketTheme.Stack(14);
        stack.Children.Add(LocketTheme.Card(LocketTheme.Stack(6,
            LocketTheme.MutedTxt("مجموع موجودی حساب‌ها"),
            LocketTheme.Txt(LocketTheme.Money(_app.TotalBankBalanceRial(), HideAmounts), 26, LocketTheme.Text, FontWeight.Bold),
            LocketTheme.MutedTxt("حساب‌های بانکی از پیامک‌های گوشی اندروید ساخته و اینجا همگام می‌شوند؛ مشخصات کارت را می‌توانید همین‌جا ویرایش کنید."))));
        if (accounts.Count == 0)
            stack.Children.Add(EmptyState("هنوز حسابی همگام نشده است. ابتدا روی گوشی اندروید پیامک‌های بانکی را وارد کنید."));
        foreach (var account in accounts)
        {
            var bank = Banks.ById(J.Str(account.Payload, "bankId"));
            var p = account.Payload;
            var details = LocketTheme.Stack(6);
            void DetailRow(string label, string value, string copyValue)
            {
                if (value.Length == 0) return;
                var row = LocketTheme.Row(10,
                    LocketTheme.MutedTxt(label),
                    new TextBlock
                    {
                        Text = value, FontFamily = LocketTheme.Font, FontSize = 13.5,
                        Foreground = LocketTheme.Text, FlowDirection = FlowDirection.LeftToRight
                    },
                    LocketTheme.SmallBtn("کپی", async () => await CopyText(copyValue, label + " کپی شد")));
                details.Children.Add(row);
            }
            DetailRow("شماره کارت", BankCardInfo.GroupCard(J.Str(p, "cardNumber")), J.Str(p, "cardNumber"));
            DetailRow("شماره حساب", J.Str(p, "accountNumber"), J.Str(p, "accountNumber"));
            DetailRow("شبا", BankCardInfo.GroupIban(J.Str(p, "iban")), BankCardInfo.FullIban(J.Str(p, "iban")));
            DetailRow("انقضا", BankCardInfo.FormatExpiry(J.Str(p, "expiry")), J.Str(p, "expiry"));
            DetailRow("CVV2", J.Str(p, "cvv2"), J.Str(p, "cvv2"));
            if (details.Children.Count == 0)
                details.Children.Add(LocketTheme.MutedTxt("مشخصات کارت ثبت نشده است."));

            var header = new Grid
            {
                FlowDirection = FlowDirection.RightToLeft,
                ColumnDefinitions = new ColumnDefinitions("*,Auto")
            };
            var titleStack = LocketTheme.Stack(3,
                LocketTheme.Row(10,
                    LocketTheme.Dot(bank.ColorHex, 14),
                    LocketTheme.Txt(J.Str(p, "displayName") is { Length: > 0 } n ? n : bank.NameFa,
                        16, LocketTheme.Text, FontWeight.Bold),
                    LocketTheme.Chip(bank.ShortNameFa),
                    J.Bool(p, "hidden") ? LocketTheme.Chip("پنهان") : new Border()),
                LocketTheme.MutedTxt($"کارت •••• {J.Str(p, "maskedTail")} • آخرین موجودی: {Jalali.FormatDateTime(J.Long(p, "latestBalanceAt"))}"));
            var balance = LocketTheme.Txt(LocketTheme.Money(J.Long(p, "latestBalanceRial"), HideAmounts),
                18, LocketTheme.Text, FontWeight.Bold);
            Grid.SetColumn(titleStack, 0);
            Grid.SetColumn(balance, 1);
            header.Children.Add(titleStack);
            header.Children.Add(balance);

            stack.Children.Add(LocketTheme.Card(LocketTheme.Stack(12,
                header,
                details,
                LocketTheme.Row(10,
                    LocketTheme.SmallBtn("ویرایش مشخصات کارت", async () =>
                        await WithDialog(() => Dialogs.EditCardDetails(this, _app, account)))))));
        }
        return stack;
    }

    private Control BuildTransactions()
    {
        var stack = LocketTheme.Stack(12);
        var search = LocketTheme.Input("جستجو در تراکنش‌ها...", _txSearch);
        search.TextChanged += (_, _) =>
        {
            _txSearch = search.Text ?? "";
            // Re-render list only (debounced by dispatcher) without losing focus is
            // complex in code-only UI; refresh on Enter instead.
        };
        search.KeyDown += (_, e) =>
        {
            if (e.Key == Avalonia.Input.Key.Enter) RenderMain();
        };
        stack.Children.Add(LocketTheme.Row(10, search,
            LocketTheme.PrimaryBtn("جستجو", () => RenderMain())));
        var query = Persian.SearchKey(_txSearch);
        var txs = _app.Store.ActiveOfType(RecordTypes.BankTransaction)
            .Where(t => query.Length == 0 ||
                        Persian.SearchKey(J.Str(t.Payload, "merchantOrCounterparty") + " " +
                                          J.Str(t.Payload, "reason")).Contains(query))
            .OrderByDescending(t => J.Long(t.Payload, "occurredAt"))
            .Take(200).ToList();
        stack.Children.Add(LocketTheme.MutedTxt(
            $"{Persian.ToPersianDigits(txs.Count.ToString())} تراکنش — برای تغییر دسته‌بندی یا دلیل روی تراکنش کلیک کنید."));
        if (txs.Count == 0) stack.Children.Add(EmptyState("تراکنشی پیدا نشد."));
        foreach (var tx in txs) stack.Children.Add(TxRow(tx));
        return stack;
    }

    private Control BuildAssets()
    {
        var stack = LocketTheme.Stack(14);
        var assets = _app.Store.ActiveOfType(RecordTypes.OtherAsset)
            .OrderByDescending(a => _app.AssetValueRial(a) ?? 0).ToList();
        stack.Children.Add(LocketTheme.Row(12,
            LocketTheme.Card(LocketTheme.Stack(4,
                LocketTheme.MutedTxt("مجموع دارایی‌های دیگر"),
                LocketTheme.Txt(LocketTheme.Money(_app.TotalOtherAssetsRial(), HideAmounts), 22, LocketTheme.Text, FontWeight.Bold))),
            LocketTheme.PrimaryBtn("افزودن دارایی", async () =>
                await WithDialog(() => Dialogs.EditAsset(this, _app, null)))));
        if (assets.Count == 0) stack.Children.Add(EmptyState("هنوز دارایی دیگری ثبت نشده است."));
        foreach (var asset in assets)
        {
            var spec = AssetCatalog.ByKey(J.Str(asset.Payload, "assetKey"));
            var unitPrice = _app.AssetUnitPriceRial(asset);
            var value = _app.AssetValueRial(asset);
            var header = new Grid
            {
                FlowDirection = FlowDirection.RightToLeft,
                ColumnDefinitions = new ColumnDefinitions("*,Auto")
            };
            var titleStack = LocketTheme.Stack(3,
                LocketTheme.Row(10,
                    LocketTheme.Dot(spec.ColorHex, 14),
                    LocketTheme.Txt(AssetCatalog.DisplayTitle(spec.Key, J.Str(asset.Payload, "customName")),
                        16, LocketTheme.Text, FontWeight.Bold),
                    LocketTheme.Chip(AssetCatalog.FormatQuantityFa(
                        J.Double(asset.Payload, "quantity"), J.Str(asset.Payload, "unitFa")))),
                LocketTheme.MutedTxt(unitPrice is null
                    ? "قیمت واحد در دسترس نیست (نرخ TGJU دریافت نشده و قیمت دستی هم ثبت نشده است)."
                    : $"قیمت واحد: {LocketTheme.Money(unitPrice.Value, HideAmounts)}"));
            var valueText = LocketTheme.Txt(value is null ? "—" : LocketTheme.Money(value.Value, HideAmounts),
                17, LocketTheme.Text, FontWeight.Bold);
            Grid.SetColumn(titleStack, 0);
            Grid.SetColumn(valueText, 1);
            header.Children.Add(titleStack);
            header.Children.Add(valueText);
            stack.Children.Add(LocketTheme.Card(LocketTheme.Stack(12,
                header,
                LocketTheme.Row(10,
                    LocketTheme.SmallBtn("ویرایش", async () =>
                        await WithDialog(() => Dialogs.EditAsset(this, _app, asset))),
                    LocketTheme.DangerBtn("حذف", async () =>
                    {
                        if (await WithDialog(() => Dialogs.Confirm(this, "حذف دارایی",
                                "این دارایی حذف شود؟ حذف روی گوشی هم همگام می‌شود.", "حذف")))
                            _app.Mutate(asset, tombstone: true);
                    })))));
        }
        return stack;
    }

    // ------------------------------------------------------------ notebook

    private Control BuildNotebook()
    {
        var tabs = SubTabs(new[]
        {
            ("notes", "یادداشت‌ها"), ("reminders", "یادآورها"), ("debts", "بدهی و چک")
        }, _notebookTab, id =>
        {
            _notebookTab = id;
            RenderMain();
        });
        Control body = _notebookTab switch
        {
            "reminders" => BuildReminders(),
            "debts" => BuildDebts(),
            _ => BuildNotes()
        };
        return LocketTheme.Stack(18, LocketTheme.H1("دفترچه"), tabs, body);
    }

    private Control BuildNotes()
    {
        var stack = LocketTheme.Stack(14);
        stack.Children.Add(LocketTheme.Row(10,
            LocketTheme.PrimaryBtn("یادداشت جدید", async () =>
                await WithDialog(() => Dialogs.EditNote(this, _app, null))),
            SubTabs(new[] { ("active", "فعال"), ("archived", "بایگانی"), ("trashed", "سطل زباله") },
                _noteFilter, id =>
                {
                    _noteFilter = id;
                    RenderMain();
                })));
        var notes = _app.Store.ActiveOfType(RecordTypes.Note)
            .Where(n => _noteFilter switch
            {
                "archived" => J.Bool(n.Payload, "archived") && !J.Bool(n.Payload, "trashed"),
                "trashed" => J.Bool(n.Payload, "trashed"),
                _ => !J.Bool(n.Payload, "archived") && !J.Bool(n.Payload, "trashed")
            })
            .OrderByDescending(n => J.Bool(n.Payload, "pinned"))
            .ThenByDescending(n => n.UpdatedAt)
            .ToList();
        if (notes.Count == 0) stack.Children.Add(EmptyState("یادداشتی اینجا نیست."));
        foreach (var note in notes)
        {
            var isChecklist = J.Str(note.Payload, "noteType") == "CHECKLIST";
            var preview = "";
            var plain = _app.DecryptNoteBody(note);
            if (plain is null) preview = "بدنه خوانا نیست.";
            else if (isChecklist)
            {
                try
                {
                    var arr = JsonNode.Parse(plain) as JsonArray;
                    var items = arr?.OfType<JsonObject>().ToList() ?? new List<JsonObject>();
                    var done = items.Count(i => J.Bool(i, "checked"));
                    preview = $"{Persian.ToPersianDigits(done.ToString())} از {Persian.ToPersianDigits(items.Count.ToString())} انجام شده — " +
                              string.Join("، ", items.Take(3).Select(i => J.Str(i, "text")));
                }
                catch { preview = ""; }
            }
            else preview = plain.Length > 160 ? plain[..160] + "…" : plain;

            var actions = LocketTheme.Row(8,
                LocketTheme.SmallBtn("ویرایش", async () =>
                    await WithDialog(() => Dialogs.EditNote(this, _app, note))),
                LocketTheme.SmallBtn(J.Bool(note.Payload, "pinned") ? "برداشتن سنجاق" : "سنجاق", () =>
                {
                    note.Payload["pinned"] = !J.Bool(note.Payload, "pinned");
                    _app.Mutate(note);
                }));
            if (_noteFilter == "trashed")
            {
                actions.Children.Add(LocketTheme.SmallBtn("بازیابی", () =>
                {
                    note.Payload["trashed"] = false;
                    J.Set(note.Payload, "trashedAt", (long?)null);
                    _app.Mutate(note);
                }));
                actions.Children.Add(LocketTheme.DangerBtn("حذف همیشگی", async () =>
                {
                    if (await WithDialog(() => Dialogs.Confirm(this, "حذف همیشگی یادداشت",
                            "این یادداشت برای همیشه حذف شود؟", "حذف همیشگی")))
                    {
                        note.Payload["bodyEncrypted"] = "";
                        note.Payload["bodyIv"] = "";
                        note.Payload["trashed"] = true;
                        _app.Mutate(note, tombstone: true);
                    }
                }));
            }
            else
            {
                actions.Children.Add(LocketTheme.SmallBtn(
                    J.Bool(note.Payload, "archived") ? "خروج از بایگانی" : "بایگانی", () =>
                    {
                        note.Payload["archived"] = !J.Bool(note.Payload, "archived");
                        note.Payload["trashed"] = false;
                        _app.Mutate(note);
                    }));
                actions.Children.Add(LocketTheme.DangerBtn("سطل زباله", () =>
                {
                    note.Payload["trashed"] = true;
                    note.Payload["trashedAt"] = AppController.NowMs();
                    _app.Mutate(note);
                }));
            }
            stack.Children.Add(LocketTheme.Card(LocketTheme.Stack(8,
                LocketTheme.Row(10,
                    LocketTheme.Txt(J.Str(note.Payload, "title"), 16, LocketTheme.Text, FontWeight.Bold),
                    J.Bool(note.Payload, "pinned") ? LocketTheme.Chip("سنجاق‌شده") : new Border(),
                    LocketTheme.Chip(isChecklist ? "چک‌لیست" : "یادداشت")),
                LocketTheme.Txt(preview, 13.5, LocketTheme.Muted),
                LocketTheme.MutedTxt(Jalali.FormatDateTime(note.UpdatedAt)),
                actions)));
        }
        return stack;
    }

    private Control BuildReminders()
    {
        var stack = LocketTheme.Stack(14);
        stack.Children.Add(LocketTheme.PrimaryBtn("یادآور جدید", async () =>
            await WithDialog(() => Dialogs.EditReminder(this, _app, null))));
        var reminders = _app.Store.ActiveOfType(RecordTypes.Reminder)
            .OrderBy(r => J.Bool(r.Payload, "completed"))
            .ThenBy(r => J.Long(r.Payload, "nextTriggerAt"))
            .ToList();
        if (reminders.Count == 0) stack.Children.Add(EmptyState("یادآوری ثبت نشده است."));
        foreach (var reminder in reminders)
        {
            var p = reminder.Payload;
            var date = new JalaliDate(J.Int(p, "targetJalaliYear"),
                J.Int(p, "targetJalaliMonth", 1), J.Int(p, "targetJalaliDay", 1));
            var completed = J.Bool(p, "completed");
            stack.Children.Add(LocketTheme.Card(LocketTheme.Stack(8,
                LocketTheme.Row(10,
                    LocketTheme.Txt(J.Str(p, "title"), 16, completed ? LocketTheme.Muted : LocketTheme.Text, FontWeight.Bold),
                    LocketTheme.Chip(NotebookLabels.ReminderKindFa(J.Str(p, "reminderType"))),
                    LocketTheme.Chip(NotebookLabels.RecurrenceFa(J.Str(p, "recurrence"))),
                    completed ? LocketTheme.Chip("انجام‌شده") : new Border()),
                LocketTheme.MutedTxt($"{Jalali.WeekdayName(date)}، {date.FormatLong()} — ساعت {Persian.Pad2(J.Int(p, "hourOfDay", 9))}:{Persian.Pad2(J.Int(p, "minuteOfHour"))}" +
                               (J.LongOrNull(p, "amountRial") is { } amount
                                   ? $" • {LocketTheme.Money(amount, HideAmounts)}" : "")),
                LocketTheme.Row(8,
                    LocketTheme.SmallBtn("ویرایش", async () =>
                        await WithDialog(() => Dialogs.EditReminder(this, _app, reminder))),
                    LocketTheme.SmallBtn(completed ? "بازگردانی" : "انجام شد", () =>
                    {
                        p["completed"] = !completed;
                        _app.Mutate(reminder);
                    }),
                    LocketTheme.DangerBtn("حذف", async () =>
                    {
                        if (await WithDialog(() => Dialogs.Confirm(this, "حذف یادآور",
                                "این یادآور حذف شود؟", "حذف")))
                            _app.Mutate(reminder, tombstone: true);
                    })))));
        }
        stack.Children.Add(LocketTheme.MutedTxt(
            "اعلان یادآورها روی گوشی اندروید انجام می‌شود؛ نسخه ویندوز یادآورها را نمایش و ویرایش می‌کند."));
        return stack;
    }

    private Control BuildDebts()
    {
        var stack = LocketTheme.Stack(14);
        stack.Children.Add(LocketTheme.PrimaryBtn("بدهی / چک جدید", async () =>
            await WithDialog(() => Dialogs.EditDebt(this, _app, null))));
        var debts = _app.Store.ActiveOfType(RecordTypes.Debt)
            .OrderBy(d => J.Long(d.Payload, "dueJalaliYear") * 10000 +
                          J.Long(d.Payload, "dueJalaliMonth") * 100 +
                          J.Long(d.Payload, "dueJalaliDay"))
            .ToList();
        if (debts.Count == 0) stack.Children.Add(EmptyState("بدهی یا چکی ثبت نشده است."));
        foreach (var debt in debts)
        {
            var p = debt.Payload;
            var status = NotebookLabels.EffectiveDebtStatus(p);
            var remaining = J.Long(p, "totalAmountRial") - J.Long(p, "paidAmountRial");
            var due = new JalaliDate(J.Int(p, "dueJalaliYear"),
                J.Int(p, "dueJalaliMonth", 1), J.Int(p, "dueJalaliDay", 1));
            var payments = _app.Store.ActiveOfType(RecordTypes.DebtPayment)
                .Where(pay => J.Str(pay.Payload, "debtId") == debt.Id && !J.Bool(pay.Payload, "undone"))
                .OrderByDescending(pay => J.Long(pay.Payload, "paidAt")).ToList();
            var cardStack = LocketTheme.Stack(8,
                LocketTheme.Row(10,
                    LocketTheme.Txt(J.Str(p, "title") is { Length: > 0 } t ? t : J.Str(p, "personName"),
                        16, LocketTheme.Text, FontWeight.Bold),
                    LocketTheme.Chip(NotebookLabels.DebtDirectionFa(J.Str(p, "direction"))),
                    LocketTheme.Chip(NotebookLabels.DebtStatusFa(status),
                        status == "OVERDUE" ? LocketTheme.Brush("#FDE8EE") : LocketTheme.ChipBg,
                        status == "OVERDUE" ? LocketTheme.Red : LocketTheme.Muted)),
                LocketTheme.MutedTxt($"{J.Str(p, "personName")} • سررسید {due.FormatLong()}"),
                LocketTheme.Row(18,
                    LocketTheme.Txt($"کل: {LocketTheme.Money(J.Long(p, "totalAmountRial"), HideAmounts)}", 13.5, LocketTheme.Muted),
                    LocketTheme.Txt($"پرداخت‌شده: {LocketTheme.Money(J.Long(p, "paidAmountRial"), HideAmounts)}", 13.5, LocketTheme.Green),
                    LocketTheme.Txt($"مانده: {LocketTheme.Money(remaining, HideAmounts)}", 14, LocketTheme.Text, FontWeight.Bold)),
                LocketTheme.Row(8,
                    LocketTheme.SmallBtn("ثبت پرداخت", async () =>
                        await WithDialog(() => Dialogs.RecordDebtPayment(this, _app, debt))),
                    LocketTheme.SmallBtn("ویرایش", async () =>
                        await WithDialog(() => Dialogs.EditDebt(this, _app, debt))),
                    LocketTheme.DangerBtn("حذف", async () =>
                    {
                        if (await WithDialog(() => Dialogs.Confirm(this, "حذف بدهی / چک",
                                "این مورد حذف شود؟", "حذف")))
                            _app.Mutate(debt, tombstone: true);
                    })));
            foreach (var payment in payments)
            {
                cardStack.Children.Add(LocketTheme.Row(10,
                    LocketTheme.MutedTxt($"پرداخت {LocketTheme.Money(J.Long(payment.Payload, "amountRial"), HideAmounts)} — {Jalali.FormatDateTime(J.Long(payment.Payload, "paidAt"))}"),
                    LocketTheme.SmallBtn("برگرداندن پرداخت", () =>
                    {
                        payment.Payload["undone"] = true;
                        _app.Mutate(payment, tombstone: true);
                        Dialogs.ReconcileDebt(_app, debt);
                    })));
            }
            stack.Children.Add(LocketTheme.Card(cardStack));
        }
        return stack;
    }

    // ------------------------------------------------------------ vault

    private List<(string Label, string ParentId)> VaultParentChoices(string kind, SyncRecord? existing)
    {
        var choices = new List<(string, string)>();
        var hierarchy = VaultHierarchy.Build(_app.Store.ActiveOfType(RecordTypes.VaultItem));
        if (kind == "LOGIN")
        {
            foreach (var inbox in hierarchy.Inboxes)
                choices.Add(($"ایمیل: {inbox.DisplayEmail}", inbox.Email.Id));
            choices.Add(("بدون ایمیل", VaultHierarchy.UnassignedParentId));
        }
        else if (kind is "TOKEN" or "TOTP")
        {
            foreach (var inbox in hierarchy.Inboxes)
            {
                choices.Add(($"ایمیل: {inbox.DisplayEmail}", inbox.Email.Id));
                foreach (var site in inbox.Sites)
                    choices.Add(($"سایت: {J.Str(site.Site.Payload, "title")}", site.Site.Id));
            }
            choices.Add(("بدون ایمیل", VaultHierarchy.UnassignedParentId));
        }
        else
        {
            choices.Add(("بدون والد", ""));
        }
        if (choices.Count == 0) choices.Add(("بدون ایمیل", VaultHierarchy.UnassignedParentId));
        return choices;
    }

    private Control VaultItemRow(SyncRecord item, int indent)
    {
        var p = item.Payload;
        var kind = J.Str(p, "itemKind");
        var secretLabel = new TextBlock
        {
            Text = "", FontFamily = LocketTheme.Font, FontSize = 14,
            Foreground = LocketTheme.Text, FlowDirection = FlowDirection.LeftToRight,
            IsVisible = false
        };
        var revealed = false;
        string? RevealText()
        {
            var (secret, _, metaJson) = _app.DecryptVaultItem(item);
            if (secret is null) return null;
            if (kind == "TOTP")
            {
                var meta = metaJson is { Length: > 0 } ? J.ParseObject(metaJson) : new JsonObject();
                var algorithm = Totp.AlgorithmFromString(J.Str(meta, "algorithm"));
                if (algorithm is null) return null;
                var code = Totp.GenerateCode(secret, algorithm.Value,
                    J.Int(meta, "digits", 6), J.Int(meta, "period", 30));
                return code is null ? null
                    : $"{code}  ({Persian.ToPersianDigits(Totp.SecondsRemaining(J.Int(meta, "period", 30)).ToString())} ثانیه)";
            }
            return secret.Length == 0 ? "—" : secret;
        }
        var actions = LocketTheme.Row(8,
            LocketTheme.SmallBtn("نمایش", () =>
            {
                revealed = !revealed;
                secretLabel.IsVisible = revealed;
                secretLabel.Text = revealed ? RevealText() ?? "خوانا نیست" : "";
            }),
            LocketTheme.SmallBtn("کپی", async () =>
            {
                var (secret, _, metaJson) = _app.DecryptVaultItem(item);
                if (secret is null) return;
                var toCopy = secret;
                if (kind == "TOTP")
                {
                    var meta = metaJson is { Length: > 0 } ? J.ParseObject(metaJson) : new JsonObject();
                    var algorithm = Totp.AlgorithmFromString(J.Str(meta, "algorithm"));
                    toCopy = algorithm is null ? secret
                        : Totp.GenerateCode(secret, algorithm.Value,
                            J.Int(meta, "digits", 6), J.Int(meta, "period", 30)) ?? secret;
                }
                await CopyText(toCopy, "کپی شد (۳۰ ثانیه دیگر پاک می‌شود)");
            }),
            LocketTheme.SmallBtn("ویرایش", async () =>
                await WithDialog(() => Dialogs.EditVaultItem(this, _app, item, kind,
                    VaultParentChoices(kind, item)))));
        if (J.Bool(p, "trashed"))
        {
            actions.Children.Add(LocketTheme.SmallBtn("بازیابی", () =>
            {
                p["trashed"] = false;
                J.Set(p, "trashedAt", (long?)null);
                _app.Mutate(item);
            }));
            actions.Children.Add(LocketTheme.DangerBtn("حذف همیشگی", async () =>
            {
                if (await WithDialog(() => Dialogs.Confirm(this, "حذف همیشگی مورد امن",
                        "این مورد برای همیشه حذف شود؟", "حذف همیشگی")))
                {
                    p["secretEncrypted"] = "";
                    p["secretIv"] = "";
                    p["notesEncrypted"] = "";
                    p["notesIv"] = "";
                    p["totpMetaEncrypted"] = "";
                    p["totpMetaIv"] = "";
                    p["trashed"] = true;
                    _app.Mutate(item, tombstone: true);
                }
            }));
        }
        else
        {
            actions.Children.Add(LocketTheme.DangerBtn("سطل زباله", () =>
            {
                p["trashed"] = true;
                p["trashedAt"] = AppController.NowMs();
                _app.Mutate(item);
            }));
        }
        var border = new Border
        {
            Background = LocketTheme.CardBg,
            BorderBrush = LocketTheme.Border,
            BorderThickness = new Thickness(1),
            CornerRadius = new CornerRadius(14),
            Padding = new Thickness(14),
            Margin = new Thickness(indent * 26, 0, 0, 0),
            Child = LocketTheme.Stack(8,
                LocketTheme.Row(10,
                    LocketTheme.Txt(J.Str(p, "title"), 15.5, LocketTheme.Text, FontWeight.Bold),
                    LocketTheme.Chip(VaultHierarchy.KindFa(kind)),
                    J.Bool(p, "favorite") ? LocketTheme.Chip("★") : new Border()),
                LocketTheme.MutedTxt(string.Join(" • ",
                    new[] { J.Str(p, "usernameOrLabel"), J.Str(p, "websiteOrApp") }
                        .Where(s => s.Length > 0))),
                secretLabel,
                actions)
        };
        return border;
    }

    private Control BuildVault()
    {
        var stack = LocketTheme.Stack(14);
        var search = LocketTheme.Input("جستجو در عنوان، نام کاربری و سایت (رمزها جستجو نمی‌شوند)...", _vaultSearch);
        search.KeyDown += (_, e) =>
        {
            if (e.Key == Avalonia.Input.Key.Enter)
            {
                _vaultSearch = search.Text ?? "";
                RenderMain();
            }
        };
        stack.Children.Add(LocketTheme.Row(10,
            LocketTheme.PrimaryBtn("ایمیل جدید", async () =>
                await WithDialog(() => Dialogs.EditVaultItem(this, _app, null, "EMAIL",
                    VaultParentChoices("EMAIL", null)))),
            LocketTheme.GhostBtn("سایت جدید", async () =>
                await WithDialog(() => Dialogs.EditVaultItem(this, _app, null, "LOGIN",
                    VaultParentChoices("LOGIN", null)))),
            LocketTheme.GhostBtn("فیلد امن / توکن", async () =>
                await WithDialog(() => Dialogs.EditVaultItem(this, _app, null, "TOKEN",
                    VaultParentChoices("TOKEN", null)))),
            LocketTheme.GhostBtn("کد یک‌بارمصرف", async () =>
                await WithDialog(() => Dialogs.EditVaultItem(this, _app, null, "TOTP",
                    VaultParentChoices("TOTP", null))))));
        stack.Children.Add(LocketTheme.Row(10, search,
            LocketTheme.PrimaryBtn("جستجو", () =>
            {
                _vaultSearch = search.Text ?? "";
                RenderMain();
            })));

        var query = Persian.SearchKey(_vaultSearch);
        bool Matches(SyncRecord r) => query.Length == 0 ||
            Persian.SearchKey(J.Str(r.Payload, "title") + " " +
                              J.Str(r.Payload, "usernameOrLabel") + " " +
                              J.Str(r.Payload, "websiteOrApp")).Contains(query);

        var hierarchy = VaultHierarchy.Build(_app.Store.ActiveOfType(RecordTypes.VaultItem));
        var any = false;
        foreach (var inbox in hierarchy.Inboxes)
        {
            var inboxMatches = Matches(inbox.Email) ||
                               inbox.ExtraFields.Any(Matches) ||
                               inbox.Sites.Any(s => Matches(s.Site) || s.ExtraFields.Any(Matches));
            if (!inboxMatches) continue;
            any = true;
            stack.Children.Add(LocketTheme.Txt($"{inbox.DisplayEmail}", 17, LocketTheme.Text, FontWeight.Bold));
            stack.Children.Add(VaultItemRow(inbox.Email, 0));
            foreach (var extra in inbox.ExtraFields.Where(Matches))
                stack.Children.Add(VaultItemRow(extra, 1));
            foreach (var site in inbox.Sites)
            {
                if (!Matches(site.Site) && !site.ExtraFields.Any(Matches)) continue;
                stack.Children.Add(VaultItemRow(site.Site, 1));
                foreach (var extra in site.ExtraFields.Where(Matches))
                    stack.Children.Add(VaultItemRow(extra, 2));
            }
        }
        var unassigned = hierarchy.Unassigned.Where(Matches).ToList();
        if (unassigned.Count > 0)
        {
            any = true;
            stack.Children.Add(LocketTheme.H2("موارد بدون ایمیل"));
            foreach (var item in unassigned) stack.Children.Add(VaultItemRow(item, 0));
        }
        var trashed = hierarchy.Trashed.Where(Matches).ToList();
        if (trashed.Count > 0)
        {
            stack.Children.Add(LocketTheme.H2("سطل زباله"));
            foreach (var item in trashed) stack.Children.Add(VaultItemRow(item, 0));
        }
        if (!any && trashed.Count == 0)
            stack.Children.Add(EmptyState("گاوصندوق خالی است؛ با «ایمیل جدید» شروع کنید."));
        return LocketTheme.Stack(18, LocketTheme.H1("گاوصندوق"), stack);
    }

    // ------------------------------------------------------------ settings

    private Control BuildSettings()
    {
        var store = _app.Store;
        var hideToggle = new CheckBox
        {
            Content = "پنهان کردن مبالغ",
            IsChecked = store.HideAmounts,
            FontFamily = LocketTheme.Font,
            FontSize = 14
        };
        hideToggle.IsCheckedChanged += (_, _) =>
        {
            store.HideAmounts = hideToggle.IsChecked == true;
            _app.SaveSettings();
            RenderMain();
        };
        var autoLockOptions = new[] { ("۱ دقیقه", 1), ("۵ دقیقه", 5), ("۱۵ دقیقه", 15), ("۳۰ دقیقه", 30), ("هرگز", 0) };
        var autoLockPicker = LocketTheme.Picker(autoLockOptions.Select(o => o.Item1),
            Math.Max(0, Array.FindIndex(autoLockOptions, o => o.Item2 == store.AutoLockMinutes)));
        autoLockPicker.SelectionChanged += (_, _) =>
        {
            store.AutoLockMinutes = autoLockOptions[Math.Max(0, autoLockPicker.SelectedIndex)].Item2;
            _app.SaveSettings();
        };

        var syncStack = LocketTheme.Stack(10,
            LocketTheme.H2("همگام‌سازی"),
            LocketTheme.MutedTxt(_app.Sync?.StatusFa ?? ""),
            LocketTheme.MutedTxt($"تغییرات در صف: {Persian.ToPersianDigits((_app.Sync?.PendingCount ?? 0).ToString())} • " +
                           $"قرنطینه: {Persian.ToPersianDigits((_app.Sync?.QuarantinedCount ?? 0).ToString())}"),
            LocketTheme.MutedTxt(store.LastSyncAt > 0
                ? $"آخرین همگام‌سازی موفق: {Jalali.FormatDateTime(store.LastSyncAt)}"
                : "هنوز همگام‌سازی موفقی انجام نشده است."),
            LocketTheme.PrimaryBtn("همگام‌سازی اکنون", async () =>
            {
                await _app.SyncNowAsync();
                RenderMain();
            }));
        foreach (var q in store.Quarantine.Take(10))
            syncStack.Children.Add(LocketTheme.Txt($"⚠ {q.RecordType}: {q.ReasonFa}", 12.5, LocketTheme.Amber));

        return LocketTheme.Stack(18,
            LocketTheme.H1("تنظیمات"),
            LocketTheme.Card(LocketTheme.Stack(8,
                LocketTheme.H2("حساب"),
                LocketTheme.Txt(store.DisplayName, 16, LocketTheme.Text, FontWeight.Bold),
                LocketTheme.MutedTxt(store.Email),
                LocketTheme.MutedTxt("این رایانه با نام «ویندوز» در دستگاه‌های حساب ثبت شده است."))),
            LocketTheme.Card(syncStack),
            LocketTheme.Card(LocketTheme.Stack(12,
                LocketTheme.H2("نمایش و قفل"),
                hideToggle,
                LocketTheme.Field("قفل خودکار پس از بی‌کاری", autoLockPicker),
                LocketTheme.Row(10,
                    LocketTheme.GhostBtn("تغییر پین", async () => await ChangePinDialog()),
                    LocketTheme.GhostBtn("قفل کردن اکنون", () =>
                    {
                        if (_fakeMode) return;
                        _app.Lock();
                        RenderPinUnlock();
                    })))),
            LocketTheme.Card(LocketTheme.Stack(10,
                LocketTheme.H2("خروج"),
                LocketTheme.MutedTxt("خروج، داده محلی این رایانه را پاک می‌کند؛ داده‌های همگام‌شده روی سرور و گوشی باقی می‌مانند."),
                LocketTheme.DangerBtn("خروج از حساب و پاک کردن داده محلی", async () =>
                {
                    if (_fakeMode) return;
                    if (await WithDialog(() => Dialogs.Confirm(this, "خروج از حساب",
                            "از حساب خارج شوید و داده محلی این رایانه پاک شود؟ تغییرات همگام‌نشده از بین می‌روند.",
                            "خروج و پاک کردن")))
                    {
                        await _app.SignOutAsync();
                        RenderSignIn();
                    }
                }))),
            LocketTheme.Card(LocketTheme.Stack(8,
                LocketTheme.H2("درباره لاکت ویندوز"),
                LocketTheme.MutedTxt("نسخه ویندوز لاکت با همان حساب و داده رمزنگاری‌شده نسخه اندروید همگام می‌شود. " +
                               "پیامک بانکی روی ویندوز خوانده نمی‌شود؛ تراکنش‌ها از گوشی می‌آیند. " +
                               "داده محلی رمزنگاری‌شده است و کلید آن با پین شما و محافظ ویندوز (DPAPI) نگهداری می‌شود."))));
    }

    private async Task ChangePinDialog()
    {
        var lengthPicker = LocketTheme.Picker(new[] { "پین ۴ رقمی", "پین ۶ رقمی" }, 0);
        var pin = LocketTheme.LatinInput("پین جدید", password: true);
        var confirm = LocketTheme.LatinInput("تکرار پین جدید", password: true);
        await WithDialog(() => Dialogs.ShowForm(this, "تغییر پین",
            new List<Control>
            {
                LocketTheme.Field("طول پین", lengthPicker),
                LocketTheme.Field("پین جدید", pin),
                LocketTheme.Field("تکرار پین جدید", confirm)
            },
            _ =>
            {
                var pinText = Persian.ToLatinDigits(pin.Text ?? "");
                var expected = lengthPicker.SelectedIndex == 1 ? 6 : 4;
                if (pinText.Length != expected || !pinText.All(char.IsDigit))
                    return $"پین باید {Persian.ToPersianDigits(expected.ToString())} رقم باشد.";
                if (pinText != Persian.ToLatinDigits(confirm.Text ?? ""))
                    return "پین و تکرار آن یکسان نیستند.";
                _app.ChangePin(pinText);
                return null;
            }, saveText: "ثبت پین جدید"));
    }
}
