using Avalonia;
using Avalonia.Controls;
using Avalonia.Media;
using Avalonia.Media.Immutable;
using Trisat.Core.Models;

namespace Trisat.Linux.ViewModels;

/// <summary>Colours of the position authentication strip, taken from the active theme palette
/// (Themes/DarkAerospaceTheme.axaml), so Day, Dark and Night all stay readable.</summary>
public sealed record PositionTrustColors(IBrush Background, IBrush Border, IBrush Foreground)
{
    public static PositionTrustColors For(PositionTrustLevel level) => level switch
    {
        PositionTrustLevel.Authenticated => Create("GoodBgBrush", "GoodBrush", "GoodBrush"),
        PositionTrustLevel.Caution => Create("WarnBgBrush", "WarnBrush", "WarnBrush"),
        PositionTrustLevel.Alert => Create("AlertBgBrush", "AlertBrush", "AlertBrush"),
        _ => Create("BgInputBrush", "BorderStrongBrush", "TextPrimaryBrush")
    };

    private static PositionTrustColors Create(string background, string border, string foreground) =>
        new(Find(background, "#1F2937"), Find(border, "#6B7280"), Find(foreground, "#D1D5DB"));

    private static IBrush Find(string key, string fallback) =>
        Application.Current is { } app && app.TryFindResource(key, app.ActualThemeVariant, out var v) && v is IBrush b
            ? b
            : new ImmutableSolidColorBrush(Color.Parse(fallback));
}

/// <summary>One OSNMA start light of the Cockpit card (same colours as iOS and Android).</summary>
public sealed record LampItem(string Label, IBrush Fill)
{
    private static readonly IBrush Red = new ImmutableSolidColorBrush(Color.Parse("#DC2626"));
    private static readonly IBrush Orange = new ImmutableSolidColorBrush(Color.Parse("#F97316"));
    private static readonly IBrush Green = new ImmutableSolidColorBrush(Color.Parse("#00C853"));
    private static readonly IBrush Blue = new ImmutableSolidColorBrush(Color.Parse("#2196F3"));
    private static readonly IBrush Off = new ImmutableSolidColorBrush(Color.Parse("#475569"));

    public static IBrush BrushFor(LightColor color) => color switch
    {
        LightColor.Red => Red,
        LightColor.Orange => Orange,
        LightColor.Green => Green,
        LightColor.Blue => Blue,
        _ => Off
    };
}
