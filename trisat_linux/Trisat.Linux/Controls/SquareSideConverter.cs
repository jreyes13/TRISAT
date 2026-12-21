using System.Globalization;
using Avalonia.Data.Converters;

namespace Trisat.Linux.Controls;

/// <summary>Turns a card width into the side of a square plot inside it (padding removed, 260 to 560 px).</summary>
public sealed class SquareSideConverter : IValueConverter
{
    public static readonly SquareSideConverter Instance = new();

    public object Convert(object? value, Type targetType, object? parameter, CultureInfo culture) =>
        value is double width && width > 0 ? Math.Clamp(width - 28, 260, 560) : 320.0;

    public object ConvertBack(object? value, Type targetType, object? parameter, CultureInfo culture) =>
        throw new NotSupportedException();
}
