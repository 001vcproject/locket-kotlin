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
/// (خانه، حسابداری، دفترچه، گاوصندوق، تنظیمات) in a Persian RTL layout.
/// No SMS on Windows — bank data arrives via the same Supabase sync as Android.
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
    private bool _dialogOpen;
    private DateTimeOffset _lastActivity = DateTimeOffset.UtcNow;
    private DispatcherTimer? _autoLockTimer;

    // Pending sign-in awaiting PIN setup.
    private (string AccountId, string Email, string DisplayName, string DeviceId, byte[] Dek)? _pendingSignIn;

    public MainWindow(AppController app, bool fakeMode = false)
    {
        _app = app;
        _fakeMode = fakeMode;
        Title = "لاکت";
        Width = 1240;
        Height = 820;
        MinWidth = 900;
        MinHeight = 600;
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
            if (!_dialogOpen && _app.IsUnlocked && _section == "settings") RenderMain();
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
        // Auto-clear after 30s if the clipboard still holds our value.
        _ = Task.Run(async () =>
        {
            await Task.Delay(TimeSpan.FromSeconds(30));
            await Dispatcher.UIThread.InvokeAsync(async () =>
            {
                var current = await clipboard.GetTextAsync();
                if (current == text) await clipboard.ClearAsync();
            });
        });
    }

    private void ShowToast(string message)
    {
        // Lightweight toast: reuse the window title area via a transient overlay is
        // overkill; update the sync-status line instead when visible.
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
        var logo = new Image
        {
            Width = 84,
            Height = 84,
            HorizontalAlignment = HorizontalAlignment.Center
        };
        try
        {
            logo.Source = new Bitmap(AssetLoader.Open(new Uri("avares://Locket/Assets/locket-logo.png")));
        }
        catch { /* cosmetic */ }
        var stack = LocketTheme.Stack(14, logo,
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
        var card = LocketTheme.Card(stack, 28);
        card.Width = 430;
        card.HorizontalAlignment = HorizontalAlignment.Center;
        card.VerticalAlignment = VerticalAlignment.Center;
        return new Grid { Children = { card } };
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
            catch (SupabaseException e)
            {
                errorText.Text = e.Message;
            }
            catch
            {
                errorText.Text = "ورود ناموفق بود؛ اتصال اینترنت را بررسی کنید.";
            }
        });
        signInBtn.HorizontalAlignment = HorizontalAlignment.Stretch;
        Content = AuthShell("لاکت", "با همان حساب لاکت اندروید وارد شوید تا داده‌ها همگام شوند.",
            LocketTheme.Field("ایمیل", email),
            LocketTheme.Field("رمز عبور", password),
            errorText,
            signInBtn,
            LocketTheme.MutedTxt("رمز عبور شما هرگز به‌صورت خام ارسال نمی‌شود و داده‌ها فقط به‌صورت رمزنگاری‌شده روی سرور قرار می‌گیرند."));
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
            if (_pendingSignIn is null)
            {
                RenderSignIn();
                return;
            }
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
            catch (Exception e)
            {
                RenderSignIn("آماده‌سازی ناموفق بود: " + e.Message);
            }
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
            if (pinText.Length == 0)
            {
                errorText.Text = "پین را وارد کنید.";
                return;
            }
            var err = _app.UnlockWithPin(pinText);
            if (err is null)
            {
                _lastActivity = DateTimeOffset.UtcNow;
                RenderMain();
            }
            else
            {
                errorText.Text = err;
                pin.Text = "";
            }
        }
        pin.KeyDown += (_, e) =>
        {
            if (e.Key == Key.Enter) TryUnlock();
        };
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
        if (!_app.IsUnlocked && !_fakeMode)
        {
            RenderPinUnlock();
            return;
        }
        var navItems = new[]
        {
            ("home", "خانه"), ("accounting", "حسابداری"), ("notebook", "دفترچه"),
            ("vault", "گاوصندوق"), ("settings", "تنظیمات")
        };
        var nav = LocketTheme.Stack(8);
        var logoRow = LocketTheme.Row(10);
        try
        {
            logoRow.Children.Add(new Image
            {
                Width = 38, Height = 38,
                Source = new Bitmap(AssetLoader.Open(new Uri("avares://Locket/Assets/locket-logo.png")))
            });
        }
        catch { /* cosmetic */ }
        logoRow.Children.Add(LocketTheme.Txt("لاکت", 21, LocketTheme.Text, FontWeight.Bold));
        nav.Children.Add(logoRow);
        nav.Children.Add(LocketTheme.MutedTxt(_app.Store.DisplayName.Length > 0
            ? _app.Store.DisplayName : _app.Store.Email));
        foreach (var (id, label) in navItems)
        {
            var active = _section == id;
            var button = LocketTheme.Btn(label, () =>
            {
                _section = id;
                RenderMain();
            }, active ? LocketTheme.NavActiveBg : LocketTheme.ChipBg, active ? Brushes.White : LocketTheme.Text);
            button.HorizontalAlignment = HorizontalAlignment.Stretch;
            button.HorizontalContentAlignment = HorizontalAlignment.Right;
            nav.Children.Add(button);
        }
        var pending = _app.Sync?.PendingCount ?? 0;
        nav.Children.Add(LocketTheme.MutedTxt(_app.Sync?.StatusFa ?? ""));
        if (pending > 0)
            nav.Children.Add(LocketTheme.Chip($"{Persian.ToPersianDigits(pending.ToString())} تغییر در صف همگام‌سازی"));
        nav.Children.Add(LocketTheme.GhostBtn("قفل کردن", () =>
        {
            if (_fakeMode) return;
            _app.Lock();
            RenderPinUnlock();
        }));

        var navBorder = new Border
        {
            Background = LocketTheme.CardBg,
            BorderBrush = LocketTheme.Border,
            BorderThickness = new Thickness(0, 0, 1, 0),
            Padding = new Thickness(18),
            Child = nav
        };

        Control content = _section switch
        {
            "accounting" => BuildAccounting(),
            "notebook" => BuildNotebook(),
            "vault" => BuildVault(),
            "settings" => BuildSettings(),
            _ => BuildHome()
        };
        var scroll = new ScrollViewer
        {
            Content = new Border { Padding = new Thickness(26), Child = content },
            FlowDirection = FlowDirection.RightToLeft
        };

        var grid = new Grid
        {
            FlowDirection = FlowDirection.RightToLeft,
            ColumnDefinitions = new ColumnDefinitions("230,*")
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
                isActive ? Brushes.White : LocketTheme.Text, 13.5, 14, 7);
            row.Children.Add(button);
        }
        return row;
    }

    private Control EmptyState(string message) =>
        LocketTheme.Card(LocketTheme.Stack(6,
            LocketTheme.Txt(message, 14.5, LocketTheme.Muted, FontWeight.SemiBold)));
}
