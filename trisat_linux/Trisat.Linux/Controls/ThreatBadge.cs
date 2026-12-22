using Avalonia;
using Avalonia.Controls;
using Avalonia.Markup.Xaml.MarkupExtensions;
using Avalonia.Media;
using Trisat.Core.Models;

namespace Trisat.Linux.Controls;

/// <summary>Label of a check result: its colours follow the tone and the active theme.</summary>
public sealed class ThreatBadge : Border
{
    public static readonly StyledProperty<string> TextProperty = AvaloniaProperty.Register<ThreatBadge, string>(nameof(Text), string.Empty);
    public static readonly StyledProperty<ThreatTone> ToneProperty = AvaloniaProperty.Register<ThreatBadge, ThreatTone>(nameof(Tone), ThreatTone.NotChecked);

    public string Text { get => GetValue(TextProperty); set => SetValue(TextProperty, value); }
    public ThreatTone Tone { get => GetValue(ToneProperty); set => SetValue(ToneProperty, value); }
    public double TextSize { get => _label.FontSize; set => _label.FontSize = value; }

    protected override void OnPropertyChanged(AvaloniaPropertyChangedEventArgs change)
    {
        base.OnPropertyChanged(change);
        if (change.Property == TextProperty) _label.Text = Text;
        else if (change.Property == ToneProperty) Recolour();
    }

    private readonly TextBlock _label = new() { FontWeight = FontWeight.Bold };

    public ThreatBadge()
    {
        CornerRadius = new CornerRadius(6);
        BorderThickness = new Thickness(1);
        Padding = new Thickness(8, 2);
        _label[!TextBlock.FontFamilyProperty] = new DynamicResourceExtension("MonoFont");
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
        this[!BackgroundProperty] = new DynamicResourceExtension(background);
        this[!BorderBrushProperty] = new DynamicResourceExtension(line);
        _label[!TextBlock.ForegroundProperty] = new DynamicResourceExtension(text);
    }
}
