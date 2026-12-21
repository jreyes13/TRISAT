using System.Globalization;
using System.Windows.Data;

namespace Trisat.Win.Controls;

/// <summary>Turns the card width into the sky plot height, so the polar plot stays square in the Cockpit column.</summary>
public sealed class SquareSideConverter : IValueConverter
{
    public static readonly SquareSideConverter Instance = new();

    public object Convert(object value, Type targetType, object parameter, CultureInfo culture) =>
        value is double width && width > 0 ? Math.Clamp(width - 28, 260, 560) : 320.0;

    public object ConvertBack(object value, Type targetType, object parameter, CultureInfo culture) =>
        throw new NotSupportedException();
}
