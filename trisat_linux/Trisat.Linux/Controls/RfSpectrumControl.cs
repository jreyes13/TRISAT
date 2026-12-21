using Avalonia;
using Avalonia.Controls;
using Avalonia.Media;
using Trisat.Core.Rf;

namespace Trisat.Linux.Controls;

/// <summary>
/// RTL-SDR spectrum around 1575.42 MHz (relative dB, one point per 8 FFT bins). The trace colour follows the
/// monitor verdict: green clean, amber elevated, red interference, muted while learning or off.
/// </summary>
public sealed class RfSpectrumControl : Control
{
    public static readonly StyledProperty<float[]?> SpectrumProperty =
        AvaloniaProperty.Register<RfSpectrumControl, float[]?>(nameof(Spectrum));

    public static readonly StyledProperty<RfLevel> LevelProperty =
        AvaloniaProperty.Register<RfSpectrumControl, RfLevel>(nameof(Level));

    private static readonly Typeface Mono = new("Ubuntu Mono, DejaVu Sans Mono, Liberation Mono, monospace");

    static RfSpectrumControl()
    {
        AffectsRender<RfSpectrumControl>(SpectrumProperty, LevelProperty);
    }

    public RfSpectrumControl()
    {
        ActualThemeVariantChanged += (_, _) => InvalidateVisual();
    }

    public float[]? Spectrum { get => GetValue(SpectrumProperty); set => SetValue(SpectrumProperty, value); }
    public RfLevel Level { get => GetValue(LevelProperty); set => SetValue(LevelProperty, value); }

    private Color ThemeColor(string key, Color fallback) =>
        this.TryFindResource(key, ActualThemeVariant, out var v) && v is ISolidColorBrush b ? b.Color : fallback;

    public override void Render(DrawingContext context)
    {
        var bounds = new Rect(Bounds.Size);
        var muted = ThemeColor("TextMutedBrush", Color.FromRgb(0x64, 0x74, 0x8B));
        context.DrawRectangle(new SolidColorBrush(Color.FromArgb(0x18, muted.R, muted.G, muted.B)), null, bounds, 6, 6);

        var centre = new Pen(new SolidColorBrush(Color.FromArgb(0x60, muted.R, muted.G, muted.B)), 1, new DashStyle(new double[] { 3, 3 }, 0));
        context.DrawLine(centre, new Point(bounds.Width / 2, 4), new Point(bounds.Width / 2, bounds.Height - 4));
        var label = new FormattedText("1575.42 MHz ±1.024 MHz", System.Globalization.CultureInfo.InvariantCulture,
            FlowDirection.LeftToRight, Mono, 10, new SolidColorBrush(muted));
        context.DrawText(label, new Point(6, bounds.Height - label.Height - 3));

        var data = Spectrum;
        if (data is null || data.Length < 2 || bounds.Width < 10 || bounds.Height < 10) return;

        double max = data.Max(), min = data.Min();
        if (max - min < 20) min = max - 20; // keep at least a 20 dB span so noise does not look like peaks
        double top = 6, height = bounds.Height - 6 - 18;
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
                double x = bounds.Width * i / (data.Length - 1);
                double y = top + height * (1 - (data[i] - min) / (max - min));
                if (i == 0) g.BeginFigure(new Point(x, y), false);
                else g.LineTo(new Point(x, y));
            }
            g.EndFigure(false);
        }
        context.DrawGeometry(null, new Pen(new SolidColorBrush(color), 1.5), geometry);
    }
}
