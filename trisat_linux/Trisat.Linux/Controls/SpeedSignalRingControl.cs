using System.Globalization;
using Avalonia;
using Avalonia.Controls;
using Avalonia.Media;
using Trisat.Core.Models;

namespace Trisat.Linux.Controls;

/// <summary>
/// Double ring, as on Android (SpeedSignalRing.kt) and iOS: the outer arc is the ground speed on an auto-ranging
/// scale, the inner arc has one segment per tracked satellite (green authenticated by OSNMA, cyan used in the fix,
/// grey tracked but not used). The centre holds speed, altitude, satellites and accuracy.
/// </summary>
public sealed class SpeedSignalRingControl : Control
{
    private static readonly int[] ScaleSteps = [30, 50, 100, 150, 200, 300, 400, 600, 800, 1000];
    private const double KmhPerMps = 3.6;
    private const double StartAngle = 140;
    private const double SweepAngle = 260;

    public static readonly StyledProperty<double?> SpeedMpsProperty =
        AvaloniaProperty.Register<SpeedSignalRingControl, double?>(nameof(SpeedMps));
    public static readonly StyledProperty<IReadOnlyList<SatelliteInfo>?> SatellitesProperty =
        AvaloniaProperty.Register<SpeedSignalRingControl, IReadOnlyList<SatelliteInfo>?>(nameof(Satellites));
    public static readonly StyledProperty<IReadOnlyList<int>?> AuthenticatedSvidsProperty =
        AvaloniaProperty.Register<SpeedSignalRingControl, IReadOnlyList<int>?>(nameof(AuthenticatedSvids));
    public static readonly StyledProperty<string> AltitudeTextProperty =
        AvaloniaProperty.Register<SpeedSignalRingControl, string>(nameof(AltitudeText), "---");
    public static readonly StyledProperty<string> AccuracyTextProperty =
        AvaloniaProperty.Register<SpeedSignalRingControl, string>(nameof(AccuracyText), "---");
    public static readonly StyledProperty<string> OsnmaLabelProperty =
        AvaloniaProperty.Register<SpeedSignalRingControl, string>(nameof(OsnmaLabel), "OSNMA STANDBY");
    public static readonly StyledProperty<IBrush?> OsnmaBrushProperty =
        AvaloniaProperty.Register<SpeedSignalRingControl, IBrush?>(nameof(OsnmaBrush));

    public double? SpeedMps { get => GetValue(SpeedMpsProperty); set => SetValue(SpeedMpsProperty, value); }
    public IReadOnlyList<SatelliteInfo>? Satellites { get => GetValue(SatellitesProperty); set => SetValue(SatellitesProperty, value); }
    public IReadOnlyList<int>? AuthenticatedSvids { get => GetValue(AuthenticatedSvidsProperty); set => SetValue(AuthenticatedSvidsProperty, value); }
    public string AltitudeText { get => GetValue(AltitudeTextProperty); set => SetValue(AltitudeTextProperty, value); }
    public string AccuracyText { get => GetValue(AccuracyTextProperty); set => SetValue(AccuracyTextProperty, value); }
    public string OsnmaLabel { get => GetValue(OsnmaLabelProperty); set => SetValue(OsnmaLabelProperty, value); }
    public IBrush? OsnmaBrush { get => GetValue(OsnmaBrushProperty); set => SetValue(OsnmaBrushProperty, value); }

    // Never steps down during the session, so the arc does not jump around in traffic
    private double _maxSeenMps;

    public SpeedSignalRingControl()
    {
        ActualThemeVariantChanged += (_, _) => InvalidateVisual();
    }

    static SpeedSignalRingControl()
    {
        AffectsRender<SpeedSignalRingControl>(SpeedMpsProperty, SatellitesProperty, AuthenticatedSvidsProperty,
            AltitudeTextProperty, AccuracyTextProperty, OsnmaLabelProperty, OsnmaBrushProperty);
    }

    private static IBrush Res(string key, string fallback) =>
        Application.Current?.TryFindResource(key, Application.Current.ActualThemeVariant, out var v) == true && v is IBrush b
            ? b
            : new SolidColorBrush(Color.Parse(fallback));

    protected override Size MeasureOverride(Size availableSize)
    {
        double side = Math.Min(double.IsInfinity(availableSize.Width) ? 360 : availableSize.Width,
            double.IsInfinity(availableSize.Height) ? 360 : availableSize.Height);
        return new Size(side, side);
    }

    public override void Render(DrawingContext ctx)
    {
        var track = Res("RingTrackBrush", "#1E293B");
        var gnss = Res("CyanAccentBrush", "#22D3EE");
        var authenticated = Res("AuthenticatedBrush", "#22C55E");
        var weak = Res("RingWeakBrush", "#475569");
        var text = Res("TextPrimaryBrush", "#E2E8F0");
        var secondary = Res("TextSecondaryBrush", "#94A3B8");

        double w = Math.Min(Bounds.Width, Bounds.Height);
        if (w < 40) return;
        var c = new Point(Bounds.Width / 2, Bounds.Height / 2);
        double outerStroke = w * 0.055, innerStroke = w * 0.038;
        double rOuter = w / 2 - outerStroke / 2 - 2;
        double rInner = rOuter - outerStroke / 2 - innerStroke / 2 - w * 0.035;

        if (SpeedMps is { } s && s > _maxSeenMps) _maxSeenMps = s;
        int maxScale = ScaleSteps.FirstOrDefault(step => step >= _maxSeenMps * KmhPerMps, ScaleSteps[^1]);
        double? kmh = SpeedMps * KmhPerMps;
        double fraction = Math.Clamp((kmh ?? 0) / maxScale, 0, 1);

        // Outer: speed
        DrawArc(ctx, c, rOuter, StartAngle, SweepAngle, new Pen(track, outerStroke, lineCap: PenLineCap.Round));
        if (fraction > 0)
            DrawArc(ctx, c, rOuter, StartAngle, SweepAngle * fraction, new Pen(gnss, outerStroke, lineCap: PenLineCap.Round));

        // Inner: one segment per satellite, authenticated first, then used, then weak
        var authSet = (AuthenticatedSvids ?? []).ToHashSet();
        var sats = (Satellites ?? [])
            .DistinctBy(x => (x.Constellation, x.Svid))
            .Select(x => (State: x.IsGalileo && authSet.Contains(x.Svid) ? 0 : x.UsedInFix ? 1 : 2, x.Cno))
            .OrderBy(x => x.State).ThenByDescending(x => x.Cno)
            .ToList();
        if (sats.Count == 0)
        {
            DrawArc(ctx, c, rInner, StartAngle, SweepAngle, new Pen(track, innerStroke));
        }
        else
        {
            double seg = SweepAngle / sats.Count, gap = Math.Min(2.5, seg * 0.3);
            for (int i = 0; i < sats.Count; i++)
            {
                var brush = sats[i].State switch { 0 => authenticated, 1 => gnss, _ => weak };
                DrawArc(ctx, c, rInner, StartAngle + i * seg + gap / 2, seg - gap, new Pen(brush, innerStroke));
            }
        }

        int nAuth = sats.Count(x => x.State == 0);
        int nUsed = sats.Count(x => x.State != 2);
        var usedCno = sats.Where(x => x.State != 2).Select(x => (double)x.Cno).ToList();

        // Centre: OSNMA chip and four equal values
        bool small = w < 300;
        double cellW = w * 0.28;
        var chipBrush = OsnmaBrush ?? secondary;
        var chip = Text(OsnmaLabel, small ? 10 : 12, chipBrush, FontWeight.Bold);
        double chipY = c.Y - w * 0.26;
        var chipRect = new Rect(c.X - chip.Width / 2 - 8, chipY - 3, chip.Width + 16, chip.Height + 6);
        ctx.DrawRectangle(null, new Pen(chipBrush, 1), chipRect, 7, 7);
        ctx.DrawText(chip, new Point(c.X - chip.Width / 2, chipY));

        string speedText = kmh is { } v ? v.ToString("F0", CultureInfo.InvariantCulture) : "---";
        double row1 = c.Y - w * 0.16, row2 = c.Y + w * 0.04;
        Cell(ctx, "SPEED", speedText, "km/h", c.X - cellW / 2, row1, small, text, secondary, secondary);
        Cell(ctx, "ALT MSL", AltitudeText, "m", c.X + cellW / 2, row1, small, text, secondary, secondary);
        Cell(ctx, "SATS", nUsed.ToString(CultureInfo.InvariantCulture), $"{nAuth} auth", c.X - cellW / 2, row2, small, text, secondary, authenticated);
        Cell(ctx, "ACCURACY", AccuracyText, "m", c.X + cellW / 2, row2, small, text, secondary, secondary);

        // Scale end labels and the signal summary in the bottom gap of the ring
        var zero = Text("0", 11, secondary);
        ctx.DrawText(zero, new Point(c.X - w * 0.30, c.Y + w * 0.36));
        var top = Text(maxScale.ToString(CultureInfo.InvariantCulture), 11, secondary);
        ctx.DrawText(top, new Point(c.X + w * 0.30 - top.Width, c.Y + w * 0.36));

        string signal = usedCno.Count > 0
            ? FormattableString.Invariant($"SIGNAL · {usedCno.Average():F0} dB-Hz avg")
            : sats.Count > 0 ? $"SIGNAL · {sats.Count} tracked, none in fix" : "SIGNAL · no satellites";
        var signalText = Text(signal, small ? 10 : 12, secondary, FontWeight.Bold);
        ctx.DrawText(signalText, new Point(c.X - signalText.Width / 2, c.Y + w * 0.40));
        var scaleText = Text($"speed scale 0–{maxScale} km/h", small ? 9 : 10, secondary);
        ctx.DrawText(scaleText, new Point(c.X - scaleText.Width / 2, c.Y + w * 0.40 + signalText.Height));
    }

    private static void Cell(DrawingContext ctx, string label, string value, string unit, double cx, double y, bool small,
        IBrush text, IBrush secondary, IBrush unitBrush)
    {
        var l = Text(label, small ? 9 : 11, secondary, FontWeight.Bold);
        var v = Text(value, small ? 20 : 28, text, FontWeight.Bold, mono: true);
        var u = Text(unit, small ? 10 : 12, unitBrush);
        ctx.DrawText(l, new Point(cx - l.Width / 2, y));
        ctx.DrawText(v, new Point(cx - v.Width / 2, y + l.Height));
        ctx.DrawText(u, new Point(cx - u.Width / 2, y + l.Height + v.Height));
    }

    private static FormattedText Text(string s, double size, IBrush brush, FontWeight weight = FontWeight.Normal, bool mono = false) =>
        new(s, CultureInfo.InvariantCulture, FlowDirection.LeftToRight,
            new Typeface(mono ? new FontFamily("monospace") : FontFamily.Default, FontStyle.Normal, weight), size, brush);

    private static void DrawArc(DrawingContext ctx, Point c, double r, double startDeg, double sweepDeg, IPen pen)
    {
        if (sweepDeg <= 0.01) return;
        static Point At(Point c, double r, double deg)
        {
            double rad = deg * Math.PI / 180;
            return new Point(c.X + r * Math.Cos(rad), c.Y + r * Math.Sin(rad));
        }
        var geometry = new StreamGeometry();
        using (var g = geometry.Open())
        {
            g.BeginFigure(At(c, r, startDeg), false);
            g.ArcTo(At(c, r, startDeg + sweepDeg), new Size(r, r), 0, sweepDeg > 180, SweepDirection.Clockwise);
            g.EndFigure(false);
        }
        ctx.DrawGeometry(null, pen, geometry);
    }
}
