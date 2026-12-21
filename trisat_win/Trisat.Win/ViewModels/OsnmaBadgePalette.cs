using System.Windows;
using System.Windows.Media;
using Trisat.Core.Models;

namespace Trisat.Win.ViewModels;

/// <summary>Colours of the OSNMA status badge and status-bar text for each reception state.
/// They come from the active theme palette (Themes/Palette.*.xaml), so Day, Dark and Night all stay readable.</summary>
public sealed record OsnmaBadgePalette(OsnmaBadgePalette.Kind Meaning, Brush Background, Brush Border, Brush Foreground)
{
    public enum Kind { Authenticated, BitwiseOnly, Unverified, Alert, NoData }

    public static OsnmaBadgePalette Authenticated => Create(Kind.Authenticated);
    public static OsnmaBadgePalette BitwiseOnly => Create(Kind.BitwiseOnly);
    public static OsnmaBadgePalette Unverified => Create(Kind.Unverified);
    public static OsnmaBadgePalette Alert => Create(Kind.Alert);
    public static OsnmaBadgePalette NoData => Create(Kind.NoData);

    public static OsnmaBadgePalette For(OsnmaReceptionStatus status, bool simulatedTamper) =>
        simulatedTamper ? Alert : status switch
        {
            OsnmaReceptionStatus.Authenticated => Authenticated,
            OsnmaReceptionStatus.BitwiseVerified => BitwiseOnly,
            OsnmaReceptionStatus.TamperDetected => Alert,
            OsnmaReceptionStatus.NotAvailable => NoData,
            _ => Unverified
        };

    /// <summary>Same meaning, colours of the theme that is active now.</summary>
    public OsnmaBadgePalette Rethemed() => Create(Meaning);

    private static OsnmaBadgePalette Create(Kind kind) => kind switch
    {
        Kind.Authenticated => new(kind, Res("GoodBgBrush", "#052E16"), Res("AuthenticatedBrush", "#22C55E"), Res("GoodBrush", "#86EFAC")),
        Kind.BitwiseOnly => new(kind, Res("InfoBgBrush", "#082F49"), Res("InfoBrush", "#0EA5E9"), Res("InfoBrush", "#7DD3FC")),
        Kind.Unverified => new(kind, Res("WarnBgBrush", "#451A03"), Res("WarnBrush", "#F59E0B"), Res("WarnBrush", "#FCD34D")),
        Kind.Alert => new(kind, Res("AlertBgBrush", "#450A0A"), Res("AlertBrush", "#EF4444"), Res("AlertBrush", "#FCA5A5")),
        _ => new(kind, Res("BgInputBrush", "#1F2937"), Res("BorderStrongBrush", "#6B7280"), Res("TextPrimaryBrush", "#D1D5DB"))
    };

    private static Brush Res(string key, string fallback) =>
        Application.Current?.TryFindResource(key) as Brush ?? Freeze(fallback);

    private static Brush Freeze(string hex)
    {
        var brush = new SolidColorBrush((Color)ColorConverter.ConvertFromString(hex));
        brush.Freeze();
        return brush;
    }
}
