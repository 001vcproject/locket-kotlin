using Avalonia;
using Avalonia.Controls;
using Avalonia.Input;
using Avalonia.Layout;
using Avalonia.Media;
using Avalonia.Media.Imaging;
using Avalonia.Platform;
using Avalonia.Threading;
using Locket.Core;

namespace Locket.Ui;

/// <summary>
/// Main window: sign-in / PIN setup / PIN unlock, then the five sections
/// (خانه، حسابداری، دفترچه، گاوصندوق، تنظیمات) in a Persian RTL Liquid-Glass shell.
/// No bank SMS on Windows — data syncs bidirectionally with Android via Supabase.
/// </summary>
public partial class MainWindow : Window
{
    private readonly AppController _app;
    private readonly bool _fakeMode;
    private string _section = "home";
    private string _accountingTab = "accounts";
    private string _notebookTab = "notes";
    private string _txSearch = "";
    private string _vaultSearch = "";
    private string _noteFilter = "active";
    private bool _showHiddenAccounts;
    private bool _dialogOpen;
    private DateTimeOffset _lastActivity = DateTimeOffset.UtcNow;
    private DispatcherTimer? _autoLockTimer;
    private (string AccountId, string Email, string DisplayName, string DeviceId, byte[] Dek)? _pendingSignIn;

    public MainWindow(AppController app, bool fakeMode = false)
    {
        _app = app;
        _fakeMode = fakeMode;
        LocketTheme.IsDark = _app.Store.DarkMode;
        Title = "لاکت";
        Width = 1280;
        Height = 840;
        MinWidth = 940;
        MinHeight = 620;
        Background = LocketTheme.Bg;
        FlowDirection = FlowDirection.RightToLeft;
        FontFamily = LocketTheme.Font;
        try
        {
            Icon = new WindowIcon(AssetLoader.Open(new Uri("avares://Locket/Assets/locket-logo.png")));
        }
        catch { /* icon is cosmetic */ }

        _app.DataChanged += () => Dispatcher.UIThread.Post(() =>
        {
            if (!_dialogOpen && _app.IsUnlocked) RenderMain();
        });
        _app.SyncStatusChanged += () => Dispatcher.UIThread.Post(() =>
        {
            if (!_dialogOpen && _app.IsUnlocked && (_section == "settings" || _section == "home")) RenderMain();
        });

        PointerPressed += (_, _) => _lastActivity = DateTimeOffset.UtcNow;
        KeyDown += (_, _) => _lastActivity = DateTimeOffset.UtcNow;
        _autoLockTimer = new DispatcherTimer { Interval = TimeSpan.FromSeconds(20) };
        _autoLockTimer.Tick += (_, _) => CheckAutoLock();
        _autoLockTimer.Start();
        _app.StartRatesTimer();

        if (_fakeMode || _app.IsUnlocked) RenderMain();
        else if (PinBundle.Load() is not null) RenderPinUnlock();
        else RenderSignIn();
    }

    public void ShowSection(string section)
    {
        _section = section;
        RenderMain();
    }

    private void ApplyThemeAndRefresh()
    {
        LocketTheme.IsDark = _app.Store.DarkMode;
        Background = LocketTheme.Bg;
        RenderMain();
    }

    private void CheckAutoLock()
    {
        if (_fakeMode || !_app.IsUnlocked) return;
        var minutes = _app.Store.AutoLockMinutes;
        if (minutes <= 0) return;
        if (DateTimeOffset.UtcNow - _lastActivity > TimeSpan.FromMinutes(minutes))
        {
            _app.Lock();
            RenderPinUnlock();
        }
    }

    private async Task<bool> WithDialog(Func<Task<bool>> dialog)
    {
        _dialogOpen = true;
        try { return await dialog(); }
        finally
        {
            _dialogOpen = false;
            if (_app.IsUnlocked) RenderMain();
        }
    }

    private async Task CopyText(string text, string toast)
    {
        var clipboard = TopLevel.GetTopLevel(this)?.Clipboard;
        if (clipboard is null) return;
        await clipboard.SetTextAsync(text);
        ShowToast(toast);
        _ = Task.Run(async () =>
        {
            await Task.Delay(TimeSpan.FromSeconds(30));
            await Dispatcher.UIThread.InvokeAsync(async () =>
            {
                try
                {
                    var current = await clipboard.GetTextAsync();
                    if (current == text) await clipboard.ClearAsync();
                }
                catch { /* clipboard busy */ }
            });
        });
    }

    private void ShowToast(string message)
    {
        Title = "لاکت — " + message;
        _ = Task.Run(async () =>
        {
            await Task.Delay(2500);
            await Dispatcher.UIThread.InvokeAsync(() => Title = "لاکت");
        });
    }

    // ------------------------------------------------------------ auth screens

    private Control AuthShell(string heading, string subheading, params Control[] children)
    {
        var logo = new Image { Width = 80, Height = 80, HorizontalAlignment = HorizontalAlignment.Center };
        try { logo.Source = new Bitmap(AssetLoader.Open(new Uri("avares://Locket/Assets/locket-logo.png"))); }
        catch { /* cosmetic */ }
        var stack = LocketTheme.Stack(14,
            logo,
            new TextBlock
            {
                Text = heading, FontSize = 26, FontWeight = FontWeight.Bold,
                Foreground = LocketTheme.Text, FontFamily = LocketTheme.Font,
                HorizontalAlignment = HorizontalAlignment.Center
            },
            new TextBlock
            {
                Text = subheading, FontSize = 13.5, Foreground = LocketTheme.Muted,
                FontFamily = LocketTheme.Font, TextWrapping = TextWrapping.Wrap,
                TextAlignment = TextAlignment.Center,
                HorizontalAlignment = HorizontalAlignment.Center
            });
        foreach (var child in children) stack.Children.Add(child);
        var card = LocketTheme.Card(stack, 30);
        card.Width = 440;
        card.HorizontalAlignment = HorizontalAlignment.Center;
        card.VerticalAlignment = VerticalAlignment.Center;
        return new Grid { Background = LocketTheme.Bg, Children = { card } };
    }

    private void RenderSignIn(string? error = null)
    {
        var email = LocketTheme.LatinInput("you@example.com");
        var password = LocketTheme.LatinInput("رمز عبور حساب", password: true);
        var errorText = LocketTheme.Txt(error ?? "", 13, LocketTheme.Red);
        var signInBtn = LocketTheme.PrimaryBtn("ورود", async () =>
        {
            var emailText = (email.Text ?? "").Trim();
            var passwordText = password.Text ?? "";
            if (!emailText.Contains('@') || passwordText.Length == 0)
            {
                errorText.Text = "ایمیل و رمز عبور را وارد کنید.";
                return;
            }
            errorText.Text = "در حال ورود و دریافت کلید حساب...";
            try
            {
                _pendingSignIn = await _app.SignInAsync(emailText, passwordText);
                RenderPinSetup();
            }
            catch (SupabaseException e) { errorText.Text = e.Message; }
            catch { errorText.Text = "ورود ناموفق بود؛ اتصال اینترنت را بررسی کنید."; }
        });
        signInBtn.HorizontalAlignment = HorizontalAlignment.Stretch;
        password.KeyDown += (_, e) => { if (e.Key == Key.Enter) signInBtn.RaiseEvent(new Avalonia.Interactivity.RoutedEventArgs(Button.ClickEvent)); };
        Content = AuthShell("لاکت", "با همان حساب لاکت اندروید وارد شوید تا داده‌ها به‌صورت رمزنگاری‌شده همگام شوند.",
            LocketTheme.Field("ایمیل", email),
            LocketTheme.Field("رمز عبور", password),
            errorText,
            signInBtn,
            LocketTheme.MutedTxt("رمز عبور شما هرگز خام ارسال نمی‌شود و داده‌ها فقط به‌صورت رمزنگاری‌شده روی سرور قرار می‌گیرند."));
    }

    private void RenderPinSetup(string? error = null)
    {
        var lengthPicker = LocketTheme.Picker(new[] { "پین ۴ رقمی", "پین ۶ رقمی" }, 0);
        var pin = LocketTheme.LatinInput("پین", password: true);
        var confirm = LocketTheme.LatinInput("تکرار پین", password: true);
        var errorText = LocketTheme.Txt(error ?? "", 13, LocketTheme.Red);
        var setupBtn = LocketTheme.PrimaryBtn("ثبت پین و شروع همگام‌سازی", async () =>
        {
            var pinText = Persian.ToLatinDigits(pin.Text ?? "");
            var confirmText = Persian.ToLatinDigits(confirm.Text ?? "");
            var expectedLength = lengthPicker.SelectedIndex == 1 ? 6 : 4;
            if (pinText.Length != expectedLength || !pinText.All(char.IsDigit))
            {
                errorText.Text = $"پین باید {Persian.ToPersianDigits(expectedLength.ToString())} رقم باشد.";
                return;
            }
            if (pinText != confirmText)
            {
                errorText.Text = "پین و تکرار آن یکسان نیستند.";
                return;
            }
            if (_pendingSignIn is null) { RenderSignIn(); return; }
            errorText.Text = "در حال آماده‌سازی و همگام‌سازی...";
            var pending = _pendingSignIn.Value;
            _pendingSignIn = null;
            try
            {
                await _app.CompleteSetupAsync(pending.AccountId, pending.Email,
                    pending.DisplayName, pending.DeviceId, pending.Dek, pinText);
                _section = "home";
                RenderMain();
            }
            catch (Exception e) { RenderSignIn("آماده‌سازی ناموفق بود: " + e.Message); }
        });
        setupBtn.HorizontalAlignment = HorizontalAlignment.Stretch;
        Content = AuthShell("قفل پین",
            "یک پین برای باز کردن لاکت روی این رایانه انتخاب کنید. کلید داده‌ها با همین پین و محافظ ویندوز (DPAPI) نگهداری می‌شود.",
            LocketTheme.Field("طول پین", lengthPicker),
            LocketTheme.Field("پین", pin),
            LocketTheme.Field("تکرار پین", confirm),
            errorText,
            setupBtn);
    }

    private void RenderPinUnlock(string? error = null)
    {
        var bundle = PinBundle.Load();
        var pin = LocketTheme.LatinInput("پین", password: true);
        var errorText = LocketTheme.Txt(error ?? "", 13, LocketTheme.Red);
        void TryUnlock()
        {
            var pinText = Persian.ToLatinDigits(pin.Text ?? "");
            if (pinText.Length == 0) { errorText.Text = "پین را وارد کنید."; return; }
            var err = _app.UnlockWithPin(pinText);
            if (err is null)
            {
                _lastActivity = DateTimeOffset.UtcNow;
                LocketTheme.IsDark = _app.Store.DarkMode;
                Background = LocketTheme.Bg;
                RenderMain();
            }
            else
            {
                errorText.Text = err;
                pin.Text = "";
            }
        }
        pin.KeyDown += (_, e) => { if (e.Key == Key.Enter) TryUnlock(); };
        var unlockBtn = LocketTheme.PrimaryBtn("باز کردن لاکت", TryUnlock);
        unlockBtn.HorizontalAlignment = HorizontalAlignment.Stretch;
        Content = AuthShell("لاکت قفل است",
            bundle is null ? "" : $"برای ادامه پین را وارد کنید. ({bundle.Email})",
            LocketTheme.Field("پین", pin),
            errorText,
            unlockBtn,
            LocketTheme.GhostBtn("ورود با رمز عبور حساب", () => RenderSignIn()));
        pin.Focus();
    }

    // ------------------------------------------------------------ main shell

    private void RenderMain()
    {
        if (!_app.IsUnlocked && !_fakeMode) { RenderPinUnlock(); return; }

        var navItems = new[]
        {
            ("home", "خانه", "●"),
            ("accounting", "حسابداری", "◆"),
            ("notebook", "دفترچه", "▤"),
            ("vault", "گاوصندوق", "◈"),
            ("settings", "تنظیمات", "⚙")
        };

        var navTop = LocketTheme.Stack(10);
        var logoRow = LocketTheme.Row(10);
        try
        {
            logoRow.Children.Add(new Border
            {
                CornerRadius = new CornerRadius(12),
                ClipToBounds = true,
                Child = new Image
                {
                    Width = 40, Height = 40,
                    Source = new Bitmap(AssetLoader.Open(new Uri("avares://Locket/Assets/locket-logo.png")))
                }
            });
        }
        catch { /* cosmetic */ }
        logoRow.Children.Add(LocketTheme.Stack(1,
            LocketTheme.Txt("لاکت", 20, LocketTheme.Text, FontWeight.Bold),
            LocketTheme.MutedTxt(_app.Store.DisplayName.Length > 0 ? _app.Store.DisplayName : _app.Store.Email, 11.5)));
        navTop.Children.Add(logoRow);
        navTop.Children.Add(new Border { Height = 1, Background = LocketTheme.Border, Margin = new Thickness(0, 6) });

        foreach (var (id, label, glyph) in navItems)
        {
            var active = _section == id;
            var btnContent = LocketTheme.Row(10,
                LocketTheme.Txt(glyph, 13, active ? Brushes.White : LocketTheme.Muted, FontWeight.Bold),
                LocketTheme.Txt(label, 14, active ? Brushes.White : LocketTheme.Text,
                    active ? FontWeight.Bold : FontWeight.Medium));
            var button = new Button
            {
                Content = btnContent,
                Background = active ? LocketTheme.NavActiveBg : Brushes.Transparent,
                BorderThickness = new Thickness(0),
                CornerRadius = new CornerRadius(12),
                Padding = new Thickness(14, 11),
                HorizontalAlignment = HorizontalAlignment.Stretch,
                HorizontalContentAlignment = HorizontalAlignment.Right,
                Cursor = new Cursor(StandardCursorType.Hand)
            };
            button.Click += (_, _) =>
            {
                _section = id;
                RenderMain();
            };
            navTop.Children.Add(button);
        }

        // Bottom sidebar status & quick actions
        var pending = _app.Sync?.PendingCount ?? 0;
        var lastSync = _app.Store.LastSyncAt;
        var syncCard = LocketTheme.SubtleCard(LocketTheme.Stack(6,
            LocketTheme.Row(6,
                LocketTheme.Dot(pending > 0 ? "#F59E0B" : "#10B981", 8),
                LocketTheme.Txt(pending > 0
                    ? $"{Persian.ToPersianDigits(pending.ToString())} در صف همگام‌سازی"
                    : "همگام", 12, LocketTheme.Text, FontWeight.SemiBold)),
            LocketTheme.MutedTxt(lastSync > 0 ? $"آخرین: {Jalali.RelativeDayLabel(lastSync)}" : "آماده همگام‌سازی", 11),
            LocketTheme.SmallBtn("همگام‌سازی اکنون", async () =>
            {
                if (_fakeMode) { ShowToast("حالت نمایشی"); return; }
                await _app.SyncNowAsync();
                RenderMain();
            })), 11);

        var bottomBar = LocketTheme.Stack(8,
            syncCard,
            LocketTheme.Row(6,
                LocketTheme.SmallBtn(LocketTheme.IsDark ? "پوسته روشن" : "پوسته تیره", () =>
                {
                    _app.Store.DarkMode = !_app.Store.DarkMode;
                    _app.SaveSettings();
                    ApplyThemeAndRefresh();
                }),
                LocketTheme.SmallBtn("قفل", () =>
                {
                    if (_fakeMode) return;
                    _app.Lock();
                    RenderPinUnlock();
                })));

        var sidebarDock = new DockPanel { LastChildFill = true };
        DockPanel.SetDock(bottomBar, Dock.Bottom);
        sidebarDock.Children.Add(bottomBar);
        sidebarDock.Children.Add(navTop);

        var navBorder = new Border
        {
            Background = LocketTheme.SidebarBg,
            BorderBrush = LocketTheme.Border,
            BorderThickness = new Thickness(1, 0, 0, 0),
            Padding = new Thickness(16, 20),
            Child = sidebarDock
        };

        Control content = _section switch
        {
            "accounting" => BuildAccounting(),
            "notebook" => BuildNotebook(),
            "vault" => BuildVault(),
            "settings" => BuildSettings(),
            _ => BuildHome()
        };

        var centered = new Border
        {
            Padding = new Thickness(28, 24),
            MaxWidth = 1080,
            HorizontalAlignment = HorizontalAlignment.Stretch,
            Child = content
        };

        var scroll = new ScrollViewer
        {
            Background = LocketTheme.Bg,
            Content = centered,
            FlowDirection = FlowDirection.RightToLeft
        };

        var grid = new Grid
        {
            Background = LocketTheme.Bg,
            FlowDirection = FlowDirection.RightToLeft,
            ColumnDefinitions = new ColumnDefinitions("248,*")
        };
        Grid.SetColumn(navBorder, 0);
        Grid.SetColumn(scroll, 1);
        grid.Children.Add(navBorder);
        grid.Children.Add(scroll);
        Content = grid;
    }

    private Control SubTabs((string Id, string Label)[] tabs, string active, Action<string> onSelect)
    {
        var row = LocketTheme.Row(8);
        foreach (var (id, label) in tabs)
        {
            var isActive = id == active;
            var button = LocketTheme.Btn(label, () => onSelect(id),
                isActive ? LocketTheme.Primary : LocketTheme.ChipBg,
                isActive ? Brushes.White : LocketTheme.Text, 13.5, 16, 8);
            row.Children.Add(button);
        }
        return row;
    }

    private Control EmptyState(string message) =>
        LocketTheme.SubtleCard(LocketTheme.Stack(6,
            LocketTheme.Txt(message, 14, LocketTheme.Muted, FontWeight.SemiBold)), 20);
}
