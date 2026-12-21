using System.Windows.Media;
using Trisat.Core.Models;

namespace Trisat.Win.ViewModels;

/// <summary>One OSNMA start light in the Cockpit tab. The lamp colours are the same in every theme,
/// so red, orange, green and blue keep their meaning (as on Linux, Android and iOS).</summary>
public sealed record LampItem(string Label, Brush Fill)
{
    private static readonly Brush Red = Frozen(0xDC, 0x26, 0x26);
    private static readonly Brush Orange = Frozen(0xF9, 0x73, 0x16);
    private static readonly Brush Green = Frozen(0x00, 0xC8, 0x53);
    private static readonly Brush Blue = Frozen(0x21, 0x96, 0xF3);
    private static readonly Brush Off = Frozen(0x47, 0x55, 0x69);

    public static Brush BrushFor(LightColor color) => color switch
    {
        LightColor.Red => Red,
        LightColor.Orange => Orange,
        LightColor.Green => Green,
        LightColor.Blue => Blue,
        _ => Off
    };

    private static Brush Frozen(byte r, byte g, byte b)
    {
        var brush = new SolidColorBrush(Color.FromRgb(r, g, b));
        brush.Freeze();
        return brush;
    }
}
