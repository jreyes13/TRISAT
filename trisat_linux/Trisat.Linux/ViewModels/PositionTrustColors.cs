using Avalonia.Media;
using Avalonia.Media.Immutable;
using Trisat.Core.Models;

namespace Trisat.Linux.ViewModels;

/// <summary>Colours of the position authentication strip (same palette as the Windows app).</summary>
public sealed record PositionTrustColors(IBrush Background, IBrush Border, IBrush Foreground)
{
    private static readonly PositionTrustColors Green = Create("#052E16", "#22C55E", "#86EFAC");
    private static readonly PositionTrustColors Amber = Create("#451A03", "#F59E0B", "#FCD34D");
    private static readonly PositionTrustColors Red = Create("#450A0A", "#EF4444", "#FCA5A5");
    private static readonly PositionTrustColors Grey = Create("#1F2937", "#6B7280", "#D1D5DB");

    public static PositionTrustColors For(PositionTrustLevel level) => level switch
    {
        PositionTrustLevel.Authenticated => Green,
        PositionTrustLevel.Caution => Amber,
        PositionTrustLevel.Alert => Red,
        _ => Grey
    };

    private static PositionTrustColors Create(string background, string border, string foreground) =>
        new(Brush(background), Brush(border), Brush(foreground));

    private static IBrush Brush(string hex) => new ImmutableSolidColorBrush(Color.Parse(hex));
}
