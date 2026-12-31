using Avalonia;
using Avalonia.Controls;
using Avalonia.Layout;
using Avalonia.Media;
using Locket.Core;

namespace Locket.Ui;

/// <summary>
/// Dual Light/Dark design system matching Android LocketColors (Liquid Glass:
/// PearlMist/SnowCanvas or MidnightSlate/DeepObsidian with RoyalBlue accent).
/// </summary>
public static class LocketTheme
{
    public static readonly FontFamily Font = new("avares://Locket/Assets/Fonts#Vazirmatn");

    public static bool IsDark { get; set; }

    public static IBrush Bg => Brush(IsDark ? "#0B1120" : "#F1F5F9");
    public static IBrush SidebarBg => Brush(IsDark ? "#0F172A" : "#FFFFFF");
    public static IBrush CardBg => Brush(IsDark ? "#131D31" : "#FFFFFF");
    public static IBrush CardSubtleBg => Brush(IsDark ? "#1A2640" : "#F8FAFC");
    public static IBrush Border => Brush(IsDark ? "#29FFFFFF" : "#180F172A");
    public static IBrush Text => Brush(IsDark ? "#F1F5F9" : "#0F172A");
    public static IBrush Muted => Brush(IsDark ? "#94A3B8" : "#475569");
    public static IBrush Primary => Brush(IsDark ? "#3B82F6" : "#2563EB");
    public static IBrush PrimaryDark => Brush("#1D4ED8");
    public static IBrush HeroEnd => Brush(IsDark ? "#0F172A" : "#172554");
    public static IBrush Green => Brush(IsDark ? "#34D399" : "#047857");
    public static IBrush GreenSoft => Brush(IsDark ? "#1F10B981" : "#ECFDF5");
    public static IBrush Red => Brush(IsDark ? "#FB7185" : "#BE123C");
    public static IBrush RedSoft => Brush(IsDark ? "#24F43F5E" : "#FFF1F2");
    public static IBrush Amber => Brush(IsDark ? "#FBBF24" : "#B45309");
    public static IBrush AmberSoft => Brush(IsDark ? "#24F59E0B" : "#FFFBEB");
    public static IBrush ChipBg => Brush(IsDark ? "#1E293B" : "#E8EEF7");
    public static IBrush NavActiveBg => Brush(IsDark ? "#2563EB" : "#2563EB");
    public static IBrush NavHoverBg => Brush(IsDark ? "#1E293B" : "#F1F5F9");
    public static IBrush InputBg => Brush(IsDark ? "#0F172A" : "#FFFFFF");

    public static SolidColorBrush Brush(string hex) => new(Color.Parse(hex));

    public static TextBlock Txt(string text, double size = 14, IBrush? color = null,
        FontWeight weight = FontWeight.Normal, TextWrapping wrap = TextWrapping.Wrap) => new()
    {
        Text = text,
        FontSize = size,
        Foreground = color ?? Text,
        FontWeight = weight,
        TextWrapping = wrap,
        FontFamily = Font
    };

    public static TextBlock H1(string text) => Txt(text, 25, Text, FontWeight.Bold);
    public static TextBlock H2(string text) => Txt(text, 16.5, Text, FontWeight.Bold);
    public static TextBlock MutedTxt(string text, double size = 12.5) => Txt(text, size, Muted);

    public static Border Card(Control content, double padding = 18, IBrush? accentBorder = null) => new()
    {
        Background = CardBg,
        BorderBrush = accentBorder ?? Border,
        BorderThickness = new Thickness(1),
        CornerRadius = new CornerRadius(18),
        Padding = new Thickness(padding),
        BoxShadow = IsDark
            ? new BoxShadows(new BoxShadow { Blur = 14, OffsetY = 4, Color = Color.Parse("#40000000") })
            : new BoxShadows(new BoxShadow { Blur = 16, OffsetY = 4, Color = Color.Parse("#0D0F172A") }),
        Child = content
    };

    public static Border SubtleCard(Control content, double padding = 14) => new()
    {
        Background = CardSubtleBg,
        BorderBrush = Border,
        BorderThickness = new Thickness(1),
        CornerRadius = new CornerRadius(14),
        Padding = new Thickness(padding),
        Child = content
    };

    public static Border AccentStripeCard(string colorHex, Control content, double padding = 16)
    {
        var stripe = new Border
        {
            Width = 5,
            Background = Brush(colorHex),
            CornerRadius = new CornerRadius(0, 18, 18, 0)
        };
        var body = new Border { Padding = new Thickness(padding), Child = content };
        var grid = new Grid
        {
            FlowDirection = FlowDirection.RightToLeft,
            ColumnDefinitions = new ColumnDefinitions("Auto,*")
        };
        Grid.SetColumn(stripe, 0);
        Grid.SetColumn(body, 1);
        grid.Children.Add(stripe);
        grid.Children.Add(body);
        return new Border
        {
            Background = CardBg,
            BorderBrush = Border,
            BorderThickness = new Thickness(1),
            CornerRadius = new CornerRadius(18),
            ClipToBounds = true,
            BoxShadow = IsDark
                ? new BoxShadows(new BoxShadow { Blur = 12, OffsetY = 3, Color = Color.Parse("#36000000") })
                : new BoxShadows(new BoxShadow { Blur = 12, OffsetY = 3, Color = Color.Parse("#0A0F172A") }),
            Child = grid
        };
    }

    public static Button PrimaryBtn(string text, Action onClick) => Btn(text, onClick, Primary, Brushes.White);
    public static Button GhostBtn(string text, Action onClick) => Btn(text, onClick, ChipBg, Text);
    public static Button DangerBtn(string text, Action onClick) => Btn(text, onClick, RedSoft, Red);
    public static Button WarningBtn(string text, Action onClick) => Btn(text, onClick, AmberSoft, Amber);
    public static Button SuccessBtn(string text, Action onClick) => Btn(text, onClick, GreenSoft, Green);
    public static Button SmallBtn(string text, Action onClick) => Btn(text, onClick, ChipBg, Text, 12.5, 11, 6);
    public static Button SmallPrimaryBtn(string text, Action onClick) => Btn(text, onClick, Primary, Brushes.White, 12.5, 12, 6);

    public static Button Btn(string text, Action onClick, IBrush bg, IBrush fg,
        double fontSize = 13.5, double padX = 16, double padY = 9)
    {
        var button = new Button
        {
            Content = new TextBlock
            {
                Text = text,
                FontFamily = Font,
                FontSize = fontSize,
                Foreground = fg,
                FontWeight = FontWeight.SemiBold
            },
            Background = bg,
            Foreground = fg,
            BorderThickness = new Thickness(0),
            CornerRadius = new CornerRadius(11),
            Padding = new Thickness(padX, padY),
            Cursor = new Avalonia.Input.Cursor(Avalonia.Input.StandardCursorType.Hand)
        };
        button.Click += (_, _) => onClick();
        return button;
    }

    public static TextBox Input(string placeholder = "", string text = "", bool password = false,
        bool multiline = false)
    {
        var box = new TextBox
        {
            Watermark = placeholder,
            Text = text,
            FontFamily = Font,
            FontSize = 14,
            Background = InputBg,
            Foreground = Text,
            BorderBrush = Border,
            BorderThickness = new Thickness(1),
            CornerRadius = new CornerRadius(11),
            Padding = new Thickness(12, 9),
            FlowDirection = FlowDirection.RightToLeft
        };
        if (password) box.PasswordChar = '●';
        if (multiline)
        {
            box.AcceptsReturn = true;
            box.TextWrapping = TextWrapping.Wrap;
            box.MinHeight = 110;
            box.VerticalContentAlignment = VerticalAlignment.Top;
        }
        return box;
    }

    /// <summary>Latin-digit input (card numbers, secrets, emails): LTR inside the RTL UI.</summary>
    public static TextBox LatinInput(string placeholder = "", string text = "", bool password = false)
    {
        var box = Input(placeholder, text, password);
        box.FlowDirection = FlowDirection.LeftToRight;
        box.TextAlignment = TextAlignment.Left;
        return box;
    }

    public static ComboBox Picker(IEnumerable<string> items, int selectedIndex = 0)
    {
        var combo = new ComboBox
        {
            ItemsSource = items.ToList(),
            SelectedIndex = selectedIndex,
            FontFamily = Font,
            FontSize = 14,
            Background = InputBg,
            Foreground = Text,
            BorderBrush = Border,
            BorderThickness = new Thickness(1),
            CornerRadius = new CornerRadius(11),
            Padding = new Thickness(12, 8),
            HorizontalAlignment = HorizontalAlignment.Stretch,
            FlowDirection = FlowDirection.RightToLeft
        };
        return combo;
    }

    public static Border Chip(string text, IBrush? bg = null, IBrush? fg = null) => new()
    {
        Background = bg ?? ChipBg,
        CornerRadius = new CornerRadius(999),
        Padding = new Thickness(10, 3),
        VerticalAlignment = VerticalAlignment.Center,
        Child = Txt(text, 11.5, fg ?? Muted, FontWeight.SemiBold, TextWrapping.NoWrap)
    };

    public static StackPanel Stack(double spacing = 12, params Control[] children)
    {
        var panel = new StackPanel { Spacing = spacing, FlowDirection = FlowDirection.RightToLeft };
        foreach (var child in children) panel.Children.Add(child);
        return panel;
    }

    public static StackPanel Row(double spacing = 10, params Control[] children)
    {
        var panel = new StackPanel
        {
            Orientation = Orientation.Horizontal,
            Spacing = spacing,
            FlowDirection = FlowDirection.RightToLeft,
            VerticalAlignment = VerticalAlignment.Center
        };
        foreach (var child in children) panel.Children.Add(child);
        return panel;
    }

    /// <summary>Right-aligned label + control form row (label above control for narrow dialogs).</summary>
    public static StackPanel Field(string label, Control control) =>
        Stack(5, MutedTxt(label, 12.5), control);

    public static string Money(long rial, bool hide, bool showSign = false) =>
        Locket.Core.Money.FormatTomanFromRial(rial, hide, showUnit: true, showSign: showSign);

    public static Border Dot(string colorHex, double size = 12) => new()
    {
        Width = size,
        Height = size,
        CornerRadius = new CornerRadius(size / 2),
        Background = Brush(colorHex),
        VerticalAlignment = VerticalAlignment.Center
    };

    public static Border KpiTile(string label, string value, IBrush accentColor, string? subtitle = null)
    {
        var stack = Stack(5,
            Row(7,
                new Border
                {
                    Width = 8, Height = 8, CornerRadius = new CornerRadius(4),
                    Background = accentColor, VerticalAlignment = VerticalAlignment.Center
                },
                MutedTxt(label, 12.5)),
            Txt(value, 18, Text, FontWeight.Bold, TextWrapping.NoWrap));
        if (!string.IsNullOrEmpty(subtitle))
            stack.Children.Add(MutedTxt(subtitle, 11.5));
        return Card(stack, 14);
    }
}
