using System.Windows;
using System.Windows.Controls;
using System.Windows.Media;
using Trisat.Core.Models;

namespace Trisat.Win.Controls;

/// <summary>Label of a check result: its colours follow the tone and the active theme.</summary>
public sealed class ThreatBadge : Border
{
    public static readonly DependencyProperty TextProperty = DependencyProperty.Register(
        nameof(Text), typeof(string), typeof(ThreatBadge),
        new PropertyMetadata(string.Empty, (d, e) => ((ThreatBadge)d)._label.Text = (string)e.NewValue));

    public static readonly DependencyProperty ToneProperty = DependencyProperty.Register(
        nameof(Tone), typeof(ThreatTone), typeof(ThreatBadge),
        new PropertyMetadata(ThreatTone.NotChecked, (d, _) => ((ThreatBadge)d).Recolour()));

    public string Text { get => (string)GetValue(TextProperty); set => SetValue(TextProperty, value); }
    public ThreatTone Tone { get => (ThreatTone)GetValue(ToneProperty); set => SetValue(ToneProperty, value); }
    public double TextSize { get => _label.FontSize; set => _label.FontSize = value; }

    private readonly TextBlock _label = new() { FontWeight = FontWeights.Bold };

    public ThreatBadge()
    {
        CornerRadius = new CornerRadius(6);
        BorderThickness = new Thickness(1);
        Padding = new Thickness(8, 2, 8, 2);
        _label.FontFamily = new FontFamily("Consolas");
        _label.FontSize = 10;
        Child = _label;
        Recolour();
    }

    private void Recolour()
    {
        var (background, line, text) = Tone switch
        {
            ThreatTone.Clear => ("GoodBgBrush", "GoodBrush", "GoodBrush"),
            ThreatTone.Caution => ("WarnBgBrush", "WarnBrush", "WarnBrush"),
            ThreatTone.Alert => ("AlertBgBrush", "AlertBrush", "AlertBrush"),
            ThreatTone.Simulated => ("InfoBgBrush", "CyanAccentBrush", "CyanAccentBrush"),
            _ => ("BgInputBrush", "BorderStrongBrush", "TextPrimaryBrush")
        };
        SetResourceReference(BackgroundProperty, background);
        SetResourceReference(BorderBrushProperty, line);
        _label.SetResourceReference(TextBlock.ForegroundProperty, text);
    }
}
