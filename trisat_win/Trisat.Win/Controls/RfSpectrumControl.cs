using System.Globalization;
using System.Windows;
using System.Windows.Media;
using Trisat.Core.Rf;

namespace Trisat.Win.Controls;

/// <summary>
/// RTL-SDR spectrum around 1575.42 MHz (relative dB, one point per 8 FFT bins). The trace colour follows the
/// monitor verdict: green clean, amber elevated, red interference, accent while learning or off.
/// </summary>
public sealed class RfSpectrumControl : FrameworkElement
{
    public static readonly DependencyProperty SpectrumProperty =
        DependencyProperty.Register(nameof(Spectrum), typeof(float[]), typeof(RfSpectrumControl),
            new FrameworkPropertyMetadata(null, FrameworkPropertyMetadataOptions.AffectsRender));

    public static readonly DependencyProperty LevelProperty =
        DependencyProperty.Register(nameof(Level), typeof(RfLevel), typeof(RfSpectrumControl),
            new FrameworkPropertyMetadata(RfLevel.Off, FrameworkPropertyMetadataOptions.AffectsRender));

    private static readonly Typeface Mono = new("Consolas");

    public float[]? Spectrum { get => (float[]?)GetValue(SpectrumProperty); set => SetValue(SpectrumProperty, value); }
    public RfLevel Level { get => (RfLevel)GetValue(LevelProperty); set => SetValue(LevelProperty, value); }

    private Color ThemeColor(string key, Color fallback) =>
        TryFindResource(key) is SolidColorBrush b ? b.Color : fallback;

    protected override void OnRender(DrawingContext dc)
    {
        double w = ActualWidth, h = ActualHeight;
        var muted = ThemeColor("TextMutedBrush", Color.FromRgb(0x64, 0x74, 0x8B));
        dc.DrawRoundedRectangle(new SolidColorBrush(Color.FromArgb(0x18, muted.R, muted.G, muted.B)), null, new Rect(0, 0, w, h), 6, 6);

        var centre = new Pen(new SolidColorBrush(Color.FromArgb(0x60, muted.R, muted.G, muted.B)), 1) { DashStyle = new DashStyle(new double[] { 3, 3 }, 0) };
        dc.DrawLine(centre, new Point(w / 2, 4), new Point(w / 2, h - 4));
        var label = new FormattedText("1575.42 MHz ±1.024 MHz", CultureInfo.InvariantCulture, FlowDirection.LeftToRight,
            Mono, 10, new SolidColorBrush(muted), VisualTreeHelper.GetDpi(this).PixelsPerDip);
        dc.DrawText(label, new Point(6, h - label.Height - 3));

        var data = Spectrum;
        if (data is null || data.Length < 2 || w < 10 || h < 10) return;

        double max = data.Max(), min = data.Min();
        if (max - min < 20) min = max - 20; // keep at least a 20 dB span so noise does not look like peaks
        double top = 6, height = h - 6 - 18;
        var color = Level switch
        {
            RfLevel.Interference => ThemeColor("AlertBrush", Color.FromRgb(0xEF, 0x44, 0x44)),
            RfLevel.Elevated => ThemeColor("WarnBrush", Color.FromRgb(0xF5, 0x9E, 0x0B)),
            RfLevel.Clean => ThemeColor("GoodBrush", Color.FromRgb(0x22, 0xC5, 0x5E)),
            _ => ThemeColor("CyanAccentBrush", Color.FromRgb(0x38, 0xBD, 0xF8))
        };
        var geometry = new StreamGeometry();
        using (var g = geometry.Open())
        {
            for (int i = 0; i < data.Length; i++)
            {
                double x = w * i / (data.Length - 1);
                double y = top + height * (1 - (data[i] - min) / (max - min));
                if (i == 0) g.BeginFigure(new Point(x, y), false, false);
                else g.LineTo(new Point(x, y), true, false);
            }
        }
        geometry.Freeze();
        dc.DrawGeometry(null, new Pen(new SolidColorBrush(color), 1.5), geometry);
    }
}
