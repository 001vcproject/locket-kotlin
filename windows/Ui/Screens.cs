using System.Globalization;
using System.Text.Json.Nodes;
using Avalonia;
using Avalonia.Controls;
using Avalonia.Input;
using Avalonia.Layout;
using Avalonia.Media;
using Avalonia.Threading;
using Locket.Core;

namespace Locket.Ui;

public partial class MainWindow
{
    private bool HideAmounts => _app.Store.HideAmounts;

    // ------------------------------------------------------------ home

    private Control BuildHome()
    {
        var display = _app.GetAccountDisplay();
        var bankTotal = display.TotalBalanceRial;
        var assetsTotal = _app.TotalOtherAssetsRial();
        var today = Jalali.Today();
        var (monthStart, monthEnd) = Jalali.MonthBoundsMillis(today.Year, today.Month);

        var monthTxs = _app.Store.ActiveOfType(RecordTypes.BankTransaction)
            .Where(t => !J.Bool(t.Payload, "pendingApproval") &&
                        !J.Bool(t.Payload, "isInternalTransfer") &&
                        !J.Bool(t.Payload, "isAdjustment") &&
                        J.Long(t.Payload, "occurredAt") >= monthStart &&
                        J.Long(t.Payload, "occurredAt") <= monthEnd)
            .ToList();
        var monthIncome = monthTxs.Where(t => J.Str(t.Payload, "direction") == "IN")
            .Sum(t => J.Long(t.Payload, "amountRial"));
        var monthExpense = monthTxs.Where(t => J.Str(t.Payload, "direction") == "OUT")
            .Sum(t => J.Long(t.Payload, "amountRial"));

        var upcomingAll = _app.Store.ActiveOfType(RecordTypes.Reminder)
            .Where(r => !J.Bool(r.Payload, "completed"))
            .OrderBy(r => J.Long(r.Payload, "nextTriggerAt"))
            .ToList();
        var upcoming = upcomingAll.Take(5).ToList();

        var openDebts = _app.Store.ActiveOfType(RecordTypes.Debt)
            .Where(d => NotebookLabels.EffectiveDebtStatus(d.Payload) is "OPEN" or "PENDING" or "OVERDUE" or "BOUNCED")
            .ToList();
        var owedToMe = openDebts.Where(d => J.Str(d.Payload, "direction") is "OWED_TO_ME" or "CHECK_RECEIVED")
            .Sum(d => J.Long(d.Payload, "totalAmountRial") - J.Long(d.Payload, "paidAmountRial"));
        var iOwe = openDebts.Where(d => J.Str(d.Payload, "direction") is "I_OWE" or "CHECK_ISSUED")
            .Sum(d => J.Long(d.Payload, "totalAmountRial") - J.Long(d.Payload, "paidAmountRial"));

        var hero = new Border
        {
            CornerRadius = new CornerRadius(22),
            Padding = new Thickness(26, 24),
            Background = new LinearGradientBrush
            {
                StartPoint = new RelativePoint(0, 0, RelativeUnit.Relative),
                EndPoint = new RelativePoint(1, 1, RelativeUnit.Relative),
                GradientStops =
                {
                    new GradientStop(Color.Parse("#1D4ED8"), 0),
                    new GradientStop(Color.Parse(LocketTheme.IsDark ? "#0F172A" : "#172554"), 1)
                }
            },
            BoxShadow = new BoxShadows(new BoxShadow { Blur = 22, OffsetY = 8, Color = Color.Parse("#2A1D4ED8") }),
            Child = LocketTheme.Stack(10,
                LocketTheme.Row(10,
                    LocketTheme.Txt("مجموع دارایی", 14, LocketTheme.Brush("#BFDBFE"), FontWeight.SemiBold),
                    LocketTheme.Chip(
                        $"{Jalali.WeekdayName(today)}، {today.FormatLong()}",
                        LocketTheme.Brush("#26FFFFFF"),
                        Brushes.White)),
                LocketTheme.Txt(LocketTheme.Money(bankTotal + assetsTotal, HideAmounts), 34, Brushes.White, FontWeight.Bold),
                LocketTheme.Row(20,
                    LocketTheme.Txt($"حساب‌های بانکی: {LocketTheme.Money(bankTotal, HideAmounts)}", 13.5, LocketTheme.Brush("#DBEAFE")),
                    LocketTheme.Txt($"دارایی‌های دیگر: {LocketTheme.Money(assetsTotal, HideAmounts)}", 13.5, LocketTheme.Brush("#DBEAFE")),
                    LocketTheme.Txt($"تعداد حساب فعال: {Persian.ToPersianDigits(display.Visible.Count.ToString())}", 13, LocketTheme.Brush("#93C5FD"))))
        };

        // 4-tile KPI row
        var kpiGrid = new Grid
        {
            FlowDirection = FlowDirection.RightToLeft,
            ColumnDefinitions = new ColumnDefinitions("*,*,*,*")
        };
        var kpiIncome = LocketTheme.KpiTile("درآمد این ماه", LocketTheme.Money(monthIncome, HideAmounts), LocketTheme.Green, Jalali.MonthName(today.Month));
        var kpiExpense = LocketTheme.KpiTile("هزینه این ماه", LocketTheme.Money(monthExpense, HideAmounts), LocketTheme.Red, Jalali.MonthName(today.Month));
        var kpiReminders = LocketTheme.KpiTile("یادآورهای پیش رو", Persian.ToPersianDigits(upcomingAll.Count.ToString()), LocketTheme.Primary,
            upcoming.Count > 0 ? $"نزدیک‌ترین: {Jalali.RelativeDayLabel(J.Long(upcoming[0].Payload, "nextTriggerAt"))}" : "موردی نیست");
        var kpiDebts = LocketTheme.KpiTile("بدهی و چک باز", LocketTheme.Money(iOwe, HideAmounts), LocketTheme.Amber,
            owedToMe > 0 ? $"طلب: {LocketTheme.Money(owedToMe, HideAmounts)}" : $"{Persian.ToPersianDigits(openDebts.Count.ToString())} مورد باز");
        kpiIncome.Margin = new Thickness(0);
        kpiExpense.Margin = new Thickness(12, 0, 0, 0);
        kpiReminders.Margin = new Thickness(12, 0, 0, 0);
        kpiDebts.Margin = new Thickness(12, 0, 0, 0);
        Grid.SetColumn(kpiIncome, 0);
        Grid.SetColumn(kpiExpense, 1);
        Grid.SetColumn(kpiReminders, 2);
        Grid.SetColumn(kpiDebts, 3);
        kpiGrid.Children.Add(kpiIncome);
        kpiGrid.Children.Add(kpiExpense);
        kpiGrid.Children.Add(kpiReminders);
        kpiGrid.Children.Add(kpiDebts);

        var ratesCard = BuildRatesCard(compact: true);

        var remindersStack = LocketTheme.Stack(10,
            LocketTheme.Row(10,
                LocketTheme.H2("یادآورهای پیش رو"),
                LocketTheme.SmallBtn("مشاهده دفترچه", () => ShowSection("notebook"))));
        if (upcoming.Count == 0) remindersStack.Children.Add(LocketTheme.MutedTxt("یادآوری در پیش نیست."));
        foreach (var reminder in upcoming)
        {
            var trigger = J.Long(reminder.Payload, "nextTriggerAt");
            remindersStack.Children.Add(LocketTheme.SubtleCard(LocketTheme.Row(10,
                LocketTheme.Chip(Jalali.RelativeDayLabel(trigger), LocketTheme.ChipBg, LocketTheme.Primary),
                LocketTheme.Stack(2,
                    LocketTheme.Txt(J.Str(reminder.Payload, "title"), 13.5, LocketTheme.Text, FontWeight.SemiBold),
                    LocketTheme.MutedTxt(Jalali.FormatDateTime(trigger), 11.5))), 10));
        }

        var recentTx = _app.Store.ActiveOfType(RecordTypes.BankTransaction)
            .Where(t => !J.Bool(t.Payload, "pendingApproval"))
            .OrderByDescending(t => J.Long(t.Payload, "occurredAt")).Take(5).ToList();
        var txStack = LocketTheme.Stack(10,
            LocketTheme.Row(10,
                LocketTheme.H2("تراکنش‌های اخیر"),
                LocketTheme.SmallBtn("همه تراکنش‌ها", () =>
                {
                    _accountingTab = "transactions";
                    ShowSection("accounting");
                })));
        if (recentTx.Count == 0) txStack.Children.Add(LocketTheme.MutedTxt("هنوز تراکنشی همگام نشده است."));
        foreach (var tx in recentTx) txStack.Children.Add(TxRow(tx, compact: true));

        var bottomGrid = new Grid
        {
            FlowDirection = FlowDirection.RightToLeft,
            ColumnDefinitions = new ColumnDefinitions("*,*")
        };
        var remCard = LocketTheme.Card(remindersStack);
        var txCard = LocketTheme.Card(txStack);
        remCard.Margin = new Thickness(0, 0, 7, 0);
        txCard.Margin = new Thickness(7, 0, 0, 0);
        Grid.SetColumn(remCard, 0);
        Grid.SetColumn(txCard, 1);
        bottomGrid.Children.Add(remCard);
        bottomGrid.Children.Add(txCard);

        return LocketTheme.Stack(18,
            LocketTheme.H1("خانه"),
            hero,
            kpiGrid,
            ratesCard,
            bottomGrid);
    }

    /// <summary>
    /// Redesigned «نرخ روز» card: clean tile layout, color-coded change pills,
    /// honest Jalali update timestamp, and NO source wording printed inside the card.
    /// </summary>
    private Control BuildRatesCard(bool compact)
    {
        var fetchedAt = _app.Store.Rates.Values.Select(r => r.FetchedAt).DefaultIfEmpty(0).Max();
        var headerLeft = LocketTheme.Stack(2,
            LocketTheme.H2("نرخ روز"),
            LocketTheme.MutedTxt(
                fetchedAt > 0
                    ? $"آخرین به‌روزرسانی: {Jalali.FormatDateTime(fetchedAt)}"
                    : "هنوز دریافت نشده است", 12));
        var refreshBtn = LocketTheme.SmallBtn("به‌روزرسانی", async () =>
        {
            if (_fakeMode) { ShowToast("حالت نمایشی"); return; }
            await _app.RefreshRatesAsync();
            RenderMain();
        });
        var header = new Grid
        {
            FlowDirection = FlowDirection.RightToLeft,
            ColumnDefinitions = new ColumnDefinitions("*,Auto")
        };
        Grid.SetColumn(headerLeft, 0);
        Grid.SetColumn(refreshBtn, 1);
        header.Children.Add(headerLeft);
        header.Children.Add(refreshBtn);

        var specs = compact
            ? AssetCatalog.HomeRateKeys.Select(AssetCatalog.ByKey).ToList()
            : AssetCatalog.Tracked.ToList();

        var grid = new Grid
        {
            FlowDirection = FlowDirection.RightToLeft,
            ColumnDefinitions = new ColumnDefinitions("*,*,*")
        };
        var rowIndex = 0;
        for (var i = 0; i < specs.Count; i += 3)
        {
            grid.RowDefinitions.Add(new RowDefinition(GridLength.Auto));
            for (var col = 0; col < 3 && i + col < specs.Count; col++)
            {
                var spec = specs[i + col];
                var rate = _app.Store.Rates.GetValueOrDefault(spec.Key);
                var isDown = rate?.ChangeDirection == "DOWN";
                var isFlat = rate?.ChangeDirection is null or "FLAT";
                var arrow = isFlat ? "" : isDown ? "▼ " : "▲ ";
                var changeText = rate?.ChangePercent is { } pct
                    ? $"{arrow}{(pct > 0 ? "+" : "")}{Persian.ToPersianDigits(pct.ToString("0.00", CultureInfo.InvariantCulture))}٪"
                    : "—";
                var badgeBg = isFlat ? LocketTheme.ChipBg : isDown ? LocketTheme.RedSoft : LocketTheme.GreenSoft;
                var badgeFg = isFlat ? LocketTheme.Muted : isDown ? LocketTheme.Red : LocketTheme.Green;

                var emblem = new Border
                {
                    Width = 30,
                    Height = 30,
                    CornerRadius = new CornerRadius(15),
                    Background = LocketTheme.Brush(spec.ColorHex),
                    Child = new TextBlock
                    {
                        Text = spec.Badge,
                        FontFamily = LocketTheme.Font,
                        FontSize = 11.5,
                        FontWeight = FontWeight.Bold,
                        Foreground = Brushes.White,
                        HorizontalAlignment = HorizontalAlignment.Center,
                        VerticalAlignment = VerticalAlignment.Center
                    }
                };

                var topRow = new Grid
                {
                    FlowDirection = FlowDirection.RightToLeft,
                    ColumnDefinitions = new ColumnDefinitions("*,Auto")
                };
                var labelRow = LocketTheme.Row(8,
                    emblem,
                    LocketTheme.Txt(spec.TitleFa, 13, LocketTheme.Text, FontWeight.SemiBold, TextWrapping.NoWrap));
                var changePill = LocketTheme.Chip(changeText, badgeBg, badgeFg);
                Grid.SetColumn(labelRow, 0);
                Grid.SetColumn(changePill, 1);
                topRow.Children.Add(labelRow);
                topRow.Children.Add(changePill);

                var priceRow = new TextBlock
                {
                    Text = rate is null ? "—" : LocketTheme.Money(rate.PriceRial, HideAmounts),
                    FontFamily = LocketTheme.Font,
                    FontSize = 17.5,
                    FontWeight = FontWeight.Bold,
                    Foreground = LocketTheme.Text,
                    Margin = new Thickness(0, 6, 0, 0)
                };

                var cell = LocketTheme.SubtleCard(LocketTheme.Stack(4, topRow, priceRow), 13);
                cell.Margin = new Thickness(5);
                Grid.SetRow(cell, rowIndex);
                Grid.SetColumn(cell, col);
                grid.Children.Add(cell);
            }
            rowIndex++;
        }

        var stack = LocketTheme.Stack(14, header, grid);
        if (_app.Store.Rates.Count == 0)
            stack.Children.Add(LocketTheme.MutedTxt("اتصال اینترنت را بررسی کنید و دوباره تلاش کنید."));
        return LocketTheme.Card(stack, 18);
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
        var merchant = J.Str(tx.Payload, "merchantOrCounterparty");
        var reason = J.Str(tx.Payload, "reason");
        var main = LocketTheme.Stack(3,
            LocketTheme.Row(8,
                LocketTheme.Dot(bank.ColorHex, 10),
                LocketTheme.Txt(merchant.Length > 0 ? merchant : bank.NameFa,
                    14, LocketTheme.Text, FontWeight.SemiBold),
                category is null
                    ? LocketTheme.Chip("بدون دسته‌بندی")
                    : LocketTheme.Chip(J.Str(category.Payload, "nameFa"))),
            LocketTheme.MutedTxt($"{bank.NameFa} • {Jalali.FormatDateTime(J.Long(tx.Payload, "occurredAt"))}" +
                                 (reason.Length > 0 ? $" • {reason}" : "")));
        var amountText = LocketTheme.Txt(
            LocketTheme.Money(signed, HideAmounts, showSign: true), 14.5,
            direction == "OUT" ? LocketTheme.Red : LocketTheme.Green, FontWeight.Bold, TextWrapping.NoWrap);
        amountText.Margin = new Thickness(12, 0, 0, 0);
        var row = new Grid
        {
            FlowDirection = FlowDirection.RightToLeft,
            ColumnDefinitions = new ColumnDefinitions("*,Auto")
        };
        Grid.SetColumn(main, 0);
        Grid.SetColumn(amountText, 1);
        row.Children.Add(main);
        row.Children.Add(amountText);
        if (compact) return LocketTheme.SubtleCard(row, 10);
        var border = new Border
        {
            Background = LocketTheme.CardBg,
            BorderBrush = LocketTheme.Border,
            BorderThickness = new Thickness(1),
            CornerRadius = new CornerRadius(14),
            Padding = new Thickness(14),
            Child = row,
            Cursor = new Cursor(StandardCursorType.Hand)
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

    private Control BuildAccountCard(AccountDisplay.DisplayAccount account)
    {
        var bank = Banks.ById(account.BankId);
        var details = LocketTheme.Stack(7);
        void DetailRow(string label, string value, string copyValue)
        {
            if (value.Length == 0) return;
            var row = LocketTheme.Row(10,
                LocketTheme.MutedTxt(label, 12.5),
                new TextBlock
                {
                    Text = value,
                    FontFamily = LocketTheme.Font,
                    FontSize = 13.5,
                    Foreground = LocketTheme.Text,
                    FlowDirection = FlowDirection.LeftToRight
                },
                LocketTheme.SmallBtn("کپی", async () => await CopyText(copyValue, label + " کپی شد")));
            details.Children.Add(row);
        }
        DetailRow("شماره کارت", BankCardInfo.GroupCard(account.CardNumber), account.CardNumber);
        DetailRow("شماره حساب", account.AccountNumber, account.AccountNumber);
        DetailRow("شبا", BankCardInfo.GroupIban(account.Iban), BankCardInfo.FullIban(account.Iban));
        DetailRow("انقضا", BankCardInfo.FormatExpiry(account.Expiry), account.Expiry);
        DetailRow("CVV2", account.Cvv2, account.Cvv2);
        if (details.Children.Count == 0)
            details.Children.Add(LocketTheme.MutedTxt("مشخصات کارت ثبت نشده است."));

        var badges = LocketTheme.Row(8,
            LocketTheme.Dot(bank.ColorHex, 12),
            LocketTheme.Txt(account.DisplayName, 16, LocketTheme.Text, FontWeight.Bold),
            LocketTheme.Chip(bank.ShortNameFa));
        if (account.Hidden)
            badges.Children.Add(LocketTheme.Chip("پنهان", LocketTheme.AmberSoft, LocketTheme.Amber));
        if (!account.IncludeInTotal)
            badges.Children.Add(LocketTheme.Chip("خارج از جمع"));
        if (account.MergedRowCount > 1)
            badges.Children.Add(LocketTheme.Chip(
                $"ادغام {Persian.ToPersianDigits(account.MergedRowCount.ToString())} رکورد",
                LocketTheme.GreenSoft, LocketTheme.Green));

        var subtitle = $"کارت •••• {Persian.ToPersianDigits(account.MaskedTail)} • " +
                       $"{Persian.ToPersianDigits(account.ApprovedTxCount.ToString())} تراکنش تأییدشده • " +
                       $"آخرین موجودی: {Jalali.FormatDateTime(account.LatestBalanceAt)}";

        var titleStack = LocketTheme.Stack(4, badges, LocketTheme.MutedTxt(subtitle, 12));
        var balance = LocketTheme.Txt(
            LocketTheme.Money(account.LatestBalanceRial, HideAmounts),
            19, LocketTheme.Text, FontWeight.Bold, TextWrapping.NoWrap);

        balance.Margin = new Thickness(12, 0, 0, 0);
        var header = new Grid
        {
            FlowDirection = FlowDirection.RightToLeft,
            ColumnDefinitions = new ColumnDefinitions("*,Auto")
        };
        Grid.SetColumn(titleStack, 0);
        Grid.SetColumn(balance, 1);
        header.Children.Add(titleStack);
        header.Children.Add(balance);

        return LocketTheme.AccentStripeCard(bank.ColorHex, LocketTheme.Stack(12,
            header,
            new Border { Height = 1, Background = LocketTheme.Border },
            details,
            LocketTheme.Row(10,
                LocketTheme.SmallBtn("ویرایش مشخصات کارت", async () =>
                    await WithDialog(() => Dialogs.EditCardDetails(this, _app, account.Primary))))), 16);
    }

    private Control BuildAccounts()
    {
        var display = _app.GetAccountDisplay();
        var stack = LocketTheme.Stack(14);

        var summaryMeta = new List<string>
        {
            $"{Persian.ToPersianDigits(display.Visible.Count.ToString())} حساب فعال"
        };
        if (display.Hidden.Count > 0)
            summaryMeta.Add($"{Persian.ToPersianDigits(display.Hidden.Count.ToString())} حساب پنهان");
        if (display.MergedDuplicateCount > 0)
            summaryMeta.Add($"{Persian.ToPersianDigits(display.MergedDuplicateCount.ToString())} رکورد تکراری ادغام شد");
        if (display.ExcludedNoTxCount > 0)
            summaryMeta.Add($"{Persian.ToPersianDigits(display.ExcludedNoTxCount.ToString())} حساب بدون تراکنش نمایش داده نشد");

        stack.Children.Add(LocketTheme.Card(LocketTheme.Stack(6,
            LocketTheme.MutedTxt("مجموع موجودی حساب‌های فعال (با تراکنش تأییدشده)"),
            LocketTheme.Txt(LocketTheme.Money(display.TotalBalanceRial, HideAmounts), 27, LocketTheme.Text, FontWeight.Bold),
            LocketTheme.MutedTxt(string.Join(" • ", summaryMeta), 12))));

        if (display.Visible.Count == 0)
            stack.Children.Add(EmptyState("هنوز حساب فعالی با تراکنش تأییدشده همگام نشده است."));

        foreach (var account in display.Visible)
            stack.Children.Add(BuildAccountCard(account));

        if (display.Hidden.Count > 0)
        {
            var toggleLabel = _showHiddenAccounts
                ? $"بستن حساب‌های پنهان ({Persian.ToPersianDigits(display.Hidden.Count.ToString())})"
                : $"نمایش حساب‌های پنهان ({Persian.ToPersianDigits(display.Hidden.Count.ToString())})";
            stack.Children.Add(LocketTheme.Row(10,
                LocketTheme.GhostBtn(toggleLabel, () =>
                {
                    _showHiddenAccounts = !_showHiddenAccounts;
                    RenderMain();
                }),
                LocketTheme.MutedTxt("حساب‌های پنهان در این بخش جدا نمایش داده می‌شوند.", 12)));

            if (_showHiddenAccounts)
            {
                foreach (var account in display.Hidden)
                    stack.Children.Add(BuildAccountCard(account));
            }
        }
        return stack;
    }

    private Control BuildTransactions()
    {
        var stack = LocketTheme.Stack(12);
        var search = LocketTheme.Input("جستجو در طرف معامله یا دلیل تراکنش...", _txSearch);
        search.HorizontalAlignment = HorizontalAlignment.Stretch;
        var countLabel = LocketTheme.MutedTxt("");
        var listPanel = LocketTheme.Stack(10);

        void PopulateList()
        {
            listPanel.Children.Clear();
            var query = Persian.SearchKey(_txSearch);
            var txs = _app.Store.ActiveOfType(RecordTypes.BankTransaction)
                .Where(t => !J.Bool(t.Payload, "pendingApproval"))
                .Where(t => query.Length == 0 ||
                            Persian.SearchKey(J.Str(t.Payload, "merchantOrCounterparty") + " " +
                                              J.Str(t.Payload, "reason")).Contains(query))
                .OrderByDescending(t => J.Long(t.Payload, "occurredAt"))
                .Take(250).ToList();
            countLabel.Text = $"{Persian.ToPersianDigits(txs.Count.ToString())} تراکنش — برای تغییر دسته‌بندی یا دلیل روی تراکنش کلیک کنید.";
            if (txs.Count == 0) listPanel.Children.Add(EmptyState("تراکنشی پیدا نشد."));
            foreach (var tx in txs) listPanel.Children.Add(TxRow(tx));
        }

        // Update only listPanel on keystrokes so search TextBox keeps focus.
        search.TextChanged += (_, _) =>
        {
            _txSearch = search.Text ?? "";
            PopulateList();
        };

        var searchRow = new Grid
        {
            FlowDirection = FlowDirection.RightToLeft,
            ColumnDefinitions = new ColumnDefinitions("*,Auto")
        };
        var clearBtn = LocketTheme.GhostBtn("پاک کردن", () =>
        {
            search.Text = "";
            _txSearch = "";
            PopulateList();
        });
        clearBtn.Margin = new Thickness(10, 0, 0, 0);
        Grid.SetColumn(search, 0);
        Grid.SetColumn(clearBtn, 1);
        searchRow.Children.Add(search);
        searchRow.Children.Add(clearBtn);

        stack.Children.Add(searchRow);
        stack.Children.Add(countLabel);
        stack.Children.Add(listPanel);
        PopulateList();
        return stack;
    }

    private Control BuildAssets()
    {
        var stack = LocketTheme.Stack(14);
        var assets = _app.Store.ActiveOfType(RecordTypes.OtherAsset)
            .OrderByDescending(a => _app.AssetValueRial(a) ?? 0).ToList();
        var topRow = new Grid
        {
            FlowDirection = FlowDirection.RightToLeft,
            ColumnDefinitions = new ColumnDefinitions("*,Auto")
        };
        var totalCard = LocketTheme.Card(LocketTheme.Stack(4,
            LocketTheme.MutedTxt("مجموع دارایی‌های دیگر"),
            LocketTheme.Txt(LocketTheme.Money(_app.TotalOtherAssetsRial(), HideAmounts), 24, LocketTheme.Text, FontWeight.Bold)));
        var addBtn = LocketTheme.PrimaryBtn("افزودن دارایی", async () =>
            await WithDialog(() => Dialogs.EditAsset(this, _app, null)));
        addBtn.VerticalAlignment = VerticalAlignment.Center;
        addBtn.Margin = new Thickness(12, 0, 0, 0);
        Grid.SetColumn(totalCard, 0);
        Grid.SetColumn(addBtn, 1);
        topRow.Children.Add(totalCard);
        topRow.Children.Add(addBtn);
        stack.Children.Add(topRow);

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
            var titleStack = LocketTheme.Stack(4,
                LocketTheme.Row(10,
                    LocketTheme.Dot(spec.ColorHex, 12),
                    LocketTheme.Txt(AssetCatalog.DisplayTitle(spec.Key, J.Str(asset.Payload, "customName")),
                        16, LocketTheme.Text, FontWeight.Bold),
                    LocketTheme.Chip(AssetCatalog.FormatQuantityFa(
                        J.Double(asset.Payload, "quantity"), J.Str(asset.Payload, "unitFa")))),
                LocketTheme.MutedTxt(unitPrice is null
                    ? "قیمت واحد در دسترس نیست."
                    : $"قیمت واحد: {LocketTheme.Money(unitPrice.Value, HideAmounts)}"));
            var valueText = LocketTheme.Txt(value is null ? "—" : LocketTheme.Money(value.Value, HideAmounts),
                18, LocketTheme.Text, FontWeight.Bold, TextWrapping.NoWrap);
            Grid.SetColumn(titleStack, 0);
            Grid.SetColumn(valueText, 1);
            header.Children.Add(titleStack);
            header.Children.Add(valueText);
            stack.Children.Add(LocketTheme.AccentStripeCard(spec.ColorHex, LocketTheme.Stack(12,
                header,
                LocketTheme.Row(10,
                    LocketTheme.SmallBtn("ویرایش", async () =>
                        await WithDialog(() => Dialogs.EditAsset(this, _app, asset))),
                    LocketTheme.DangerBtn("حذف", async () =>
                    {
                        if (await WithDialog(() => Dialogs.Confirm(this, "حذف دارایی",
                                "این دارایی حذف شود؟ حذف روی گوشی هم همگام می‌شود.", "حذف")))
                            _app.Mutate(asset, tombstone: true);
                    }))), 16));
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
            var isPinned = J.Bool(note.Payload, "pinned");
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
                              string.Join("، ", items.Take(4).Select(i => J.Str(i, "text")));
                }
                catch { preview = ""; }
            }
            else preview = plain.Length > 180 ? plain[..180] + "…" : plain;

            var badges = LocketTheme.Row(8,
                LocketTheme.Txt(J.Str(note.Payload, "title"), 16, LocketTheme.Text, FontWeight.Bold),
                LocketTheme.Chip(isChecklist ? "چک‌لیست" : "یادداشت"));
            if (isPinned)
                badges.Children.Add(LocketTheme.Chip("سنجاق‌شده", LocketTheme.AmberSoft, LocketTheme.Amber));

            var actions = LocketTheme.Row(8,
                LocketTheme.SmallBtn("ویرایش", async () =>
                    await WithDialog(() => Dialogs.EditNote(this, _app, note))),
                LocketTheme.SmallBtn(isPinned ? "برداشتن سنجاق" : "سنجاق", () =>
                {
                    note.Payload["pinned"] = !isPinned;
                    _app.Mutate(note);
                }));
            if (_noteFilter == "trashed")
            {
                actions.Children.Add(LocketTheme.SuccessBtn("بازیابی", () =>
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
            var accent = isPinned ? "#F59E0B" : isChecklist ? "#10B981" : "#3B82F6";
            stack.Children.Add(LocketTheme.AccentStripeCard(accent, LocketTheme.Stack(8,
                badges,
                LocketTheme.Txt(preview, 13.5, LocketTheme.Muted),
                LocketTheme.MutedTxt(Jalali.FormatDateTime(note.UpdatedAt), 11.5),
                actions), 16));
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
            var badges = LocketTheme.Row(8,
                LocketTheme.Txt(J.Str(p, "title"), 16, completed ? LocketTheme.Muted : LocketTheme.Text, FontWeight.Bold),
                LocketTheme.Chip(NotebookLabels.ReminderKindFa(J.Str(p, "reminderType"))),
                LocketTheme.Chip(NotebookLabels.RecurrenceFa(J.Str(p, "recurrence"))));
            if (completed)
                badges.Children.Add(LocketTheme.Chip("انجام‌شده", LocketTheme.GreenSoft, LocketTheme.Green));
            stack.Children.Add(LocketTheme.AccentStripeCard(completed ? "#10B981" : "#2563EB", LocketTheme.Stack(8,
                badges,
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
                    }))), 16));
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
            var isUrgent = status is "OVERDUE" or "BOUNCED";
            var isSettled = status is "SETTLED" or "CLEARED";
            var accent = isUrgent ? "#E11D48" : isSettled ? "#10B981" : "#F59E0B";

            var cardStack = LocketTheme.Stack(9,
                LocketTheme.Row(10,
                    LocketTheme.Txt(J.Str(p, "title") is { Length: > 0 } t ? t : J.Str(p, "personName"),
                        16, LocketTheme.Text, FontWeight.Bold),
                    LocketTheme.Chip(NotebookLabels.DebtDirectionFa(J.Str(p, "direction"))),
                    LocketTheme.Chip(NotebookLabels.DebtStatusFa(status),
                        isUrgent ? LocketTheme.RedSoft : isSettled ? LocketTheme.GreenSoft : LocketTheme.ChipBg,
                        isUrgent ? LocketTheme.Red : isSettled ? LocketTheme.Green : LocketTheme.Muted)),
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
                cardStack.Children.Add(LocketTheme.SubtleCard(LocketTheme.Row(10,
                    LocketTheme.MutedTxt($"پرداخت {LocketTheme.Money(J.Long(payment.Payload, "amountRial"), HideAmounts)} — {Jalali.FormatDateTime(J.Long(payment.Payload, "paidAt"))}"),
                    LocketTheme.SmallBtn("برگرداندن پرداخت", () =>
                    {
                        payment.Payload["undone"] = true;
                        _app.Mutate(payment, tombstone: true);
                        Dialogs.ReconcileDebt(_app, debt);
                    })), 8));
            }
            stack.Children.Add(LocketTheme.AccentStripeCard(accent, cardStack, 16));
        }
        return stack;
    }

    // ------------------------------------------------------------ vault (simplified email-first)

    private List<(string Label, string ParentId)> VaultParentChoices(SyncRecord? existing)
    {
        var choices = new List<(string, string)>();
        var hierarchy = VaultHierarchy.BuildSimplified(_app.Store.ActiveOfType(RecordTypes.VaultItem));
        foreach (var inbox in hierarchy.Inboxes)
            choices.Add(($"ایمیل: {inbox.DisplayEmail}", inbox.Email.Id));
        choices.Add(("بدون ایمیل", VaultHierarchy.UnassignedParentId));
        return choices;
    }

    private Control VaultSecretRow(SyncRecord item, bool isEmailHeaderRow)
    {
        var p = item.Payload;
        var kind = J.Str(p, "itemKind");
        var secretLabel = new TextBlock
        {
            Text = "••••••••••••",
            FontFamily = LocketTheme.Font,
            FontSize = 13.5,
            Foreground = LocketTheme.Muted,
            FlowDirection = FlowDirection.LeftToRight
        };
        var revealed = false;
        var hideTimer = new DispatcherTimer { Interval = TimeSpan.FromSeconds(20) };

        void HideSecret()
        {
            revealed = false;
            hideTimer.Stop();
            secretLabel.Text = "••••••••••••";
            secretLabel.Foreground = LocketTheme.Muted;
        }
        hideTimer.Tick += (_, _) => HideSecret();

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

        var revealBtn = LocketTheme.SmallBtn("نمایش", () =>
        {
            if (revealed) { HideSecret(); return; }
            revealed = true;
            secretLabel.Text = RevealText() ?? "خوانا نیست";
            secretLabel.Foreground = LocketTheme.Text;
            hideTimer.Stop();
            hideTimer.Start();
        });

        var copyBtn = LocketTheme.SmallBtn("کپی", async () =>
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
        });

        var actions = LocketTheme.Row(6,
            revealBtn,
            copyBtn,
            LocketTheme.SmallBtn("ویرایش", async () =>
                await WithDialog(() => Dialogs.EditVaultItem(this, _app, item, kind,
                    VaultParentChoices(item)))));

        if (J.Bool(p, "trashed"))
        {
            actions.Children.Add(LocketTheme.SuccessBtn("بازیابی", () =>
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
            actions.Children.Add(LocketTheme.DangerBtn("حذف", () =>
            {
                p["trashed"] = true;
                p["trashedAt"] = AppController.NowMs();
                _app.Mutate(item);
            }));
        }

        var labelText = isEmailHeaderRow ? "رمز عبور ایمیل" : J.Str(p, "title");
        var metaHint = isEmailHeaderRow
            ? ""
            : string.Join(" • ", new[] { J.Str(p, "usernameOrLabel"), J.Str(p, "websiteOrApp") }.Where(s => s.Length > 0));

        var headRow = LocketTheme.Row(8,
            LocketTheme.Txt(labelText, 14, LocketTheme.Text, FontWeight.SemiBold),
            isEmailHeaderRow
                ? new Border()
                : LocketTheme.Chip(VaultHierarchy.KindFa(kind),
                    kind == "LOGIN" ? LocketTheme.AmberSoft : LocketTheme.ChipBg,
                    kind == "LOGIN" ? LocketTheme.Amber : LocketTheme.Muted));
        if (J.Bool(p, "favorite") && !isEmailHeaderRow)
            headRow.Children.Add(LocketTheme.Chip("★"));

        var leftCol = LocketTheme.Stack(4, headRow);
        if (metaHint.Length > 0) leftCol.Children.Add(LocketTheme.MutedTxt(metaHint, 12));
        leftCol.Children.Add(secretLabel);

        actions.Margin = new Thickness(12, 0, 0, 0);
        var grid = new Grid
        {
            FlowDirection = FlowDirection.RightToLeft,
            ColumnDefinitions = new ColumnDefinitions("*,Auto")
        };
        Grid.SetColumn(leftCol, 0);
        Grid.SetColumn(actions, 1);
        grid.Children.Add(leftCol);
        grid.Children.Add(actions);

        return LocketTheme.SubtleCard(grid, 11);
    }

    private Control BuildVault()
    {
        var listPanel = LocketTheme.Stack(14);
        var search = LocketTheme.Input("جستجو در ایمیل، عنوان و نام کاربری (رمزها جستجو نمی‌شوند)...", _vaultSearch);
        search.HorizontalAlignment = HorizontalAlignment.Stretch;

        void PopulateVault()
        {
            listPanel.Children.Clear();
            var query = Persian.SearchKey(_vaultSearch);
            bool Matches(SyncRecord r) => query.Length == 0 ||
                Persian.SearchKey(J.Str(r.Payload, "title") + " " +
                                  J.Str(r.Payload, "usernameOrLabel") + " " +
                                  J.Str(r.Payload, "websiteOrApp")).Contains(query);

            var hierarchy = VaultHierarchy.BuildSimplified(_app.Store.ActiveOfType(RecordTypes.VaultItem));
            var any = false;
            foreach (var inbox in hierarchy.Inboxes)
            {
                var matchingFields = inbox.Fields.Where(Matches).ToList();
                if (!Matches(inbox.Email) && matchingFields.Count == 0) continue;
                any = true;

                var emailTitle = LocketTheme.Stack(2,
                    LocketTheme.Row(8,
                        new TextBlock
                        {
                            Text = inbox.DisplayEmail,
                            FontFamily = LocketTheme.Font,
                            FontSize = 17,
                            FontWeight = FontWeight.Bold,
                            Foreground = LocketTheme.Text,
                            FlowDirection = FlowDirection.LeftToRight
                        },
                        J.Bool(inbox.Email.Payload, "favorite")
                            ? LocketTheme.Chip("★", LocketTheme.AmberSoft, LocketTheme.Amber)
                            : new Border()),
                    LocketTheme.MutedTxt(
                        $"{Persian.ToPersianDigits((1 + inbox.Fields.Count).ToString())} مقدار (رمز ایمیل + فیلدهای زیرمجموعه)", 12));

                var copyAllBtn = LocketTheme.SmallPrimaryBtn("کپی همه", async () =>
                {
                    var text = VaultHierarchy.FormatCopyAll(inbox, _app.DecryptVaultItem);
                    await CopyText(text, "همه اطلاعات ایمیل کپی شد (۳۰ ثانیه دیگر پاک می‌شود)");
                });

                copyAllBtn.Margin = new Thickness(12, 0, 0, 0);
                var headerGrid = new Grid
                {
                    FlowDirection = FlowDirection.RightToLeft,
                    ColumnDefinitions = new ColumnDefinitions("*,Auto")
                };
                Grid.SetColumn(emailTitle, 0);
                Grid.SetColumn(copyAllBtn, 1);
                headerGrid.Children.Add(emailTitle);
                headerGrid.Children.Add(copyAllBtn);

                var cardBody = LocketTheme.Stack(10,
                    headerGrid,
                    VaultSecretRow(inbox.Email, isEmailHeaderRow: true));
                foreach (var field in matchingFields)
                    cardBody.Children.Add(VaultSecretRow(field, isEmailHeaderRow: false));

                listPanel.Children.Add(LocketTheme.AccentStripeCard("#2563EB", cardBody, 16));
            }

            var unassigned = hierarchy.Unassigned.Where(Matches).ToList();
            if (unassigned.Count > 0)
            {
                any = true;
                var body = LocketTheme.Stack(10, LocketTheme.H2("موارد بدون ایمیل"));
                foreach (var item in unassigned) body.Children.Add(VaultSecretRow(item, isEmailHeaderRow: false));
                listPanel.Children.Add(LocketTheme.Card(body, 16));
            }

            var trashed = hierarchy.Trashed.Where(Matches).ToList();
            if (trashed.Count > 0)
            {
                var body = LocketTheme.Stack(10, LocketTheme.H2("سطل زباله"));
                foreach (var item in trashed) body.Children.Add(VaultSecretRow(item, isEmailHeaderRow: false));
                listPanel.Children.Add(LocketTheme.Card(body, 16));
            }

            if (!any && trashed.Count == 0)
                listPanel.Children.Add(EmptyState("گاوصندوق خالی است؛ با «ایمیل جدید» شروع کنید."));
        }

        search.TextChanged += (_, _) =>
        {
            _vaultSearch = search.Text ?? "";
            PopulateVault();
        };

        var toolbar = LocketTheme.Row(10,
            LocketTheme.PrimaryBtn("ایمیل جدید", async () =>
                await WithDialog(() => Dialogs.EditVaultItem(this, _app, null, "EMAIL",
                    VaultParentChoices(null)))),
            LocketTheme.GhostBtn("فیلد امن / توکن", async () =>
                await WithDialog(() => Dialogs.EditVaultItem(this, _app, null, "TOKEN",
                    VaultParentChoices(null)))),
            LocketTheme.GhostBtn("کد یک‌بارمصرف", async () =>
                await WithDialog(() => Dialogs.EditVaultItem(this, _app, null, "TOTP",
                    VaultParentChoices(null)))));

        var searchRow = new Grid
        {
            FlowDirection = FlowDirection.RightToLeft,
            ColumnDefinitions = new ColumnDefinitions("*,Auto")
        };
        var clearBtn = LocketTheme.GhostBtn("پاک کردن", () =>
        {
            search.Text = "";
            _vaultSearch = "";
            PopulateVault();
        });
        clearBtn.Margin = new Thickness(10, 0, 0, 0);
        Grid.SetColumn(search, 0);
        Grid.SetColumn(clearBtn, 1);
        searchRow.Children.Add(search);
        searchRow.Children.Add(clearBtn);

        PopulateVault();
        return LocketTheme.Stack(16,
            LocketTheme.H1("گاوصندوق"),
            LocketTheme.MutedTxt("ساختار ساده بر پایه ایمیل: رمز عبور و همه توکن‌ها و فیلدهای امن هر ایمیل یک‌جا نمایش داده می‌شوند. همه رمزها پنهان می‌مانند و ۲۰ ثانیه پس از نمایش دوباره پنهان می‌شوند.", 12.5),
            toolbar,
            searchRow,
            listPanel);
    }

    // ------------------------------------------------------------ settings

    private Control BuildActiveSessionsCard()
    {
        var devices = _app.Devices;
        var nowMs = AppController.NowMs();
        var classification = DeviceSessionCleanup.Classify(devices, nowMs);

        var headerLeft = LocketTheme.Stack(2,
            LocketTheme.H2("نشست‌ها و دستگاه‌های فعال"),
            LocketTheme.MutedTxt("دستگاه‌های قدیمی (۳۰+ روز بدون فعالیت) و تکراری علامت‌گذاری می‌شوند و با یک کلیک پاک‌سازی می‌شوند.", 12));
        var refreshBtn = LocketTheme.SmallBtn("به‌روزرسانی", async () =>
        {
            if (_fakeMode) { ShowToast("حالت نمایشی"); return; }
            await _app.RefreshDevicesAsync();
            RenderMain();
        });
        refreshBtn.Margin = new Thickness(10, 0, 0, 0);
        var header = new Grid
        {
            FlowDirection = FlowDirection.RightToLeft,
            ColumnDefinitions = new ColumnDefinitions("*,Auto")
        };
        Grid.SetColumn(headerLeft, 0);
        Grid.SetColumn(refreshBtn, 1);
        header.Children.Add(headerLeft);
        header.Children.Add(refreshBtn);

        var stack = LocketTheme.Stack(10, header);
        if (!string.IsNullOrEmpty(_app.LastDevicesError))
            stack.Children.Add(LocketTheme.Txt(_app.LastDevicesError, 12.5, LocketTheme.Red));

        if (classification.HasCleanupTargets)
        {
            var targets = classification.CleanupTargetIds.ToList();
            stack.Children.Add(LocketTheme.WarningBtn(
                $"پاک‌سازی نشست‌های قدیمی و تکراری ({Persian.ToPersianDigits(targets.Count.ToString())})",
                async () =>
                {
                    if (_fakeMode) { ShowToast("حالت نمایشی — پاک‌سازی انجام نشد"); return; }
                    if (await WithDialog(() => Dialogs.Confirm(this, "پاک‌سازی نشست‌های قدیمی و تکراری",
                            $"{Persian.ToPersianDigits(targets.Count.ToString())} نشست قدیمی یا تکراری لغو شود؟ این رایانه همیشه محافظت می‌شود.",
                            "پاک‌سازی")))
                    {
                        var (revoked, failed, err) = await _app.CleanupOldDevicesAsync(targets);
                        ShowToast(failed == 0
                            ? $"{Persian.ToPersianDigits(revoked.ToString())} نشست پاک‌سازی شد"
                            : err ?? "برخی نشست‌ها پاک‌سازی نشدند");
                        RenderMain();
                    }
                }));
        }

        var sorted = devices
            .OrderByDescending(d => d.IsCurrent)
            .ThenBy(d => d.RevokedAt is not null)
            .ThenByDescending(d => d.LastSeenAt)
            .ToList();

        if (sorted.Count == 0)
            stack.Children.Add(LocketTheme.MutedTxt("فهرست دستگاه‌ها هنوز دریافت نشده است؛ روی «به‌روزرسانی» بزنید."));

        foreach (var device in sorted)
        {
            var isRevoked = device.RevokedAt is not null;
            var isStale = classification.StaleIds.Contains(device.Id);
            var isDup = classification.DuplicateIds.Contains(device.Id);
            var platformFa = device.Platform.Equals("windows", StringComparison.OrdinalIgnoreCase) ? "ویندوز" : "اندروید";

            var titleRow = LocketTheme.Row(8,
                LocketTheme.Txt(device.DeviceName, 14.5, isRevoked ? LocketTheme.Muted : LocketTheme.Text, FontWeight.Bold),
                LocketTheme.Chip(platformFa));
            if (device.IsCurrent)
                titleRow.Children.Add(LocketTheme.Chip("همین رایانه", LocketTheme.GreenSoft, LocketTheme.Green));
            if (isRevoked)
                titleRow.Children.Add(LocketTheme.Chip("لغوشده", LocketTheme.RedSoft, LocketTheme.Red));
            if (isDup)
                titleRow.Children.Add(LocketTheme.Chip("تکراری", LocketTheme.AmberSoft, LocketTheme.Amber));
            if (isStale)
                titleRow.Children.Add(LocketTheme.Chip("قدیمی (۳۰+ روز)", LocketTheme.AmberSoft, LocketTheme.Amber));

            var seenText = $"اولین ورود: {Jalali.FormatDateTime(device.FirstSeenAt)} • آخرین فعالیت: {Jalali.FormatDateTime(device.LastSeenAt)}";
            var actions = LocketTheme.Row(6);
            if (!isRevoked)
            {
                actions.Children.Add(LocketTheme.SmallBtn("تغییر نام", async () =>
                {
                    if (_fakeMode) { ShowToast("حالت نمایشی"); return; }
                    await WithDialog(() => Dialogs.RenameDevice(this, _app, device));
                }));
                if (!device.IsCurrent)
                {
                    actions.Children.Add(LocketTheme.DangerBtn("لغو دسترسی", async () =>
                    {
                        if (_fakeMode) { ShowToast("حالت نمایشی"); return; }
                        if (await WithDialog(() => Dialogs.Confirm(this, "لغو دسترسی دستگاه",
                                $"دسترسی «{device.DeviceName}» فوراً قطع شود؟", "لغو دسترسی")))
                        {
                            var err = await _app.RevokeDeviceAsync(device.Id);
                            if (err is not null) ShowToast(err);
                            RenderMain();
                        }
                    }));
                }
            }

            actions.Margin = new Thickness(12, 0, 0, 0);
            var rowGrid = new Grid
            {
                FlowDirection = FlowDirection.RightToLeft,
                ColumnDefinitions = new ColumnDefinitions("*,Auto")
            };
            var info = LocketTheme.Stack(3, titleRow, LocketTheme.MutedTxt(seenText, 12));
            Grid.SetColumn(info, 0);
            Grid.SetColumn(actions, 1);
            rowGrid.Children.Add(info);
            rowGrid.Children.Add(actions);

            stack.Children.Add(LocketTheme.SubtleCard(rowGrid, 12));
        }

        if (devices.Any(d => !d.IsCurrent && d.RevokedAt is null))
        {
            stack.Children.Add(LocketTheme.DangerBtn("لغو همه دستگاه‌های دیگر", async () =>
            {
                if (_fakeMode) { ShowToast("حالت نمایشی"); return; }
                if (await WithDialog(() => Dialogs.Confirm(this, "لغو همه دستگاه‌های دیگر",
                        "دسترسی تمام دستگاه‌های دیگر قطع شود؟ فقط همین رایانه متصل می‌ماند.", "لغو همه")))
                {
                    var err = await _app.SignOutEverywhereAsync();
                    if (err is not null) ShowToast(err);
                    RenderMain();
                }
            }));
        }

        return LocketTheme.Card(stack, 18);
    }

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
        var darkToggle = new CheckBox
        {
            Content = "پوسته تیره",
            IsChecked = store.DarkMode,
            FontFamily = LocketTheme.Font,
            FontSize = 14
        };
        darkToggle.IsCheckedChanged += (_, _) =>
        {
            store.DarkMode = darkToggle.IsChecked == true;
            _app.SaveSettings();
            ApplyThemeAndRefresh();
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
                if (_fakeMode) { ShowToast("حالت نمایشی"); return; }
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
                LocketTheme.MutedTxt("این رایانه با پلتفرم «ویندوز» در دستگاه‌های حساب ثبت شده است."))),
            BuildActiveSessionsCard(),
            LocketTheme.Card(syncStack),
            LocketTheme.Card(LocketTheme.Stack(12,
                LocketTheme.H2("نمایش و قفل"),
                darkToggle,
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
                                     "قوانین نمایش و ادغام حساب‌ها دقیقاً مشابه اندروید است. " +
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
