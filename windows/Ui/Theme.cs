using Avalonia;
using Avalonia.Controls;
using Avalonia.Layout;
using Avalonia.Media;
using Locket.Core;

namespace Locket.Ui;

/// <summary>Light Liquid-Glass palette from Android LocketColors (PearlMist/SnowCanvas, RoyalBlue).</summary>
public static class LocketTheme
{
    public static readonly FontFamily Font = new("avares://Locket/Assets/Fonts#Vazirmatn");

    public static readonly IBrush Bg = Brush("#F2F4F7");
    public static readonly IBrush CardBg = Brush("#FFFFFF");
    public static readonly IBrush Border = Brush("#1F0F172A");
    public static readonly IBrush Text = Brush("#0F172A");
    public static readonly IBrush Muted = Brush("#475569");
    public static readonly IBrush Primary = Brush("#2563EB");
    public static readonly IBrush PrimaryDark = Brush("#1D4ED8");
    public static readonly IBrush HeroEnd = Brush("#172554");
    public static readonly IBrush Green = Brush("#047857");
    public static readonly IBrush Red = Brush("#BE123C");
    public static readonly IBrush Amber = Brush("#B45309");
    public static readonly IBrush ChipBg = Brush("#E8EEF7");
    public static readonly IBrush NavActiveBg = Brush("#2563EB");
    public static readonly IBrush InputBg = Brush("#FFFFFF");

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

    public static TextBlock H1(string text) => Txt(text, 24, Text, FontWeight.Bold);
    public static TextBlock H2(string text) => Txt(text, 17, Text, FontWeight.SemiBold);
    public static TextBlock MutedTxt(string text, double size = 12.5) => Txt(text, size, Muted);

    public static Border Card(Control content, double padding = 16) => new()
    {
        Background = CardBg,
        BorderBrush = Border,
        BorderThickness = new Thickness(1),
        CornerRadius = new CornerRadius(16),
        Padding = new Thickness(padding),
        Child = content
    };

    public static Button PrimaryBtn(string text, Action onClick) => Btn(text, onClick, Primary, Brushes.White);
    public static Button GhostBtn(string text, Action onClick) => Btn(text, onClick, ChipBg, Text);
    public static Button DangerBtn(string text, Action onClick) => Btn(text, onClick, Brush("#FDE8EE"), Red);
    public static Button SmallBtn(string text, Action onClick) => Btn(text, onClick, ChipBg, Text, 12.5, 10, 5);

    public static Button Btn(string text, Action onClick, IBrush bg, IBrush fg,
        double fontSize = 14, double padX = 16, double padY = 9)
    {
        var button = new Button
        {
            Content = new TextBlock
            {
                Text = text, FontFamily = Font, FontSize = fontSize, Foreground = fg,
                FontWeight = FontWeight.SemiBold
            },
            Background = bg,
            Foreground = fg,
            BorderThickness = new Thickness(0),
            CornerRadius = new CornerRadius(10),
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
            CornerRadius = new CornerRadius(10),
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
            CornerRadius = new CornerRadius(10),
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
        Child = Txt(text, 12, fg ?? Muted, FontWeight.SemiBold)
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
}
