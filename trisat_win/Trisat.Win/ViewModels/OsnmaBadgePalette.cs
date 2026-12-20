using System.Windows.Media;
using Trisat.Core.Models;

namespace Trisat.Win.ViewModels;

/// <summary>Colours of the OSNMA status badge and status-bar text for each reception state.</summary>
public sealed record OsnmaBadgePalette(Brush Background, Brush Border, Brush Foreground)
{
    public static readonly OsnmaBadgePalette Authenticated = Create("#052E16", "#22C55E", "#86EFAC");
    public static readonly OsnmaBadgePalette BitwiseOnly = Create("#082F49", "#0EA5E9", "#7DD3FC");
    public static readonly OsnmaBadgePalette Unverified = Create("#451A03", "#F59E0B", "#FCD34D");
    public static readonly OsnmaBadgePalette Alert = Create("#450A0A", "#EF4444", "#FCA5A5");
    public static readonly OsnmaBadgePalette NoData = Create("#1F2937", "#6B7280", "#D1D5DB");

    public static OsnmaBadgePalette For(OsnmaReceptionStatus status, bool simulatedTamper) =>
        simulatedTamper ? Alert : status switch
        {
            OsnmaReceptionStatus.Authenticated => Authenticated,
            OsnmaReceptionStatus.BitwiseVerified => BitwiseOnly,
            OsnmaReceptionStatus.TamperDetected => Alert,
            OsnmaReceptionStatus.NotAvailable => NoData,
            _ => Unverified
        };

    private static OsnmaBadgePalette Create(string background, string border, string foreground) =>
        new(Freeze(background), Freeze(border), Freeze(foreground));

    private static Brush Freeze(string hex)
    {
        var brush = new SolidColorBrush((Color)ColorConverter.ConvertFromString(hex));
        brush.Freeze();
        return brush;
    }
}
