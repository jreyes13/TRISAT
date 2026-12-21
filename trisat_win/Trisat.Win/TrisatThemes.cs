using System.IO;
using System.Windows;
using Microsoft.Win32;

namespace Trisat.Win;

/// <summary>Theme chosen by the user: Auto follows Windows (Settings › Personalization › Colors), Night is red on
/// black to keep night vision. Same four modes and order as Android (ThemeMode.kt), iOS and Linux.</summary>
public enum ThemeMode { Auto, Day, Dark, Night }

public static class TrisatThemes
{
    private const string PaletteMarker = "Themes/Palette.";

    private static string SettingsPath => Path.Combine(
        Environment.GetFolderPath(Environment.SpecialFolder.ApplicationData), "trisat", "theme");

    /// <summary>The mode the user picked (may be Auto).</summary>
    public static ThemeMode Current { get; private set; } = ThemeMode.Auto;

    /// <summary>The palette on screen: Auto resolved to Day or Dark.</summary>
    public static ThemeMode Effective => Current == ThemeMode.Auto
        ? (WindowsUsesLightTheme() ? ThemeMode.Day : ThemeMode.Dark)
        : Current;

    public static bool IsNight => Effective == ThemeMode.Night;

    /// <summary>Raised on the UI thread after the palette changed; code-drawn controls redraw on it.</summary>
    public static event EventHandler? Changed;

    public static ThemeMode Next(ThemeMode mode) => (ThemeMode)(((int)mode + 1) % 4);

    private static bool _followingSystem;

    /// <summary>Applies the mode to the whole app and remembers it for the next start.</summary>
    public static void Apply(ThemeMode mode, bool save = true)
    {
        Current = mode;
        SwapPalette(Effective);
        if (!_followingSystem)
        {
            _followingSystem = true;
            SystemEvents.UserPreferenceChanged += (_, e) =>
            {
                if (Current == ThemeMode.Auto && e.Category == UserPreferenceCategory.General)
                    Application.Current?.Dispatcher.InvokeAsync(() => SwapPalette(Effective));
            };
        }
        if (!save) return;
        try
        {
            Directory.CreateDirectory(Path.GetDirectoryName(SettingsPath)!);
            File.WriteAllText(SettingsPath, mode.ToString());
        }
        catch (IOException) { }
        catch (UnauthorizedAccessException) { }
    }

    public static ThemeMode LoadSaved()
    {
        try
        {
            return File.Exists(SettingsPath) && Enum.TryParse<ThemeMode>(File.ReadAllText(SettingsPath).Trim(), out var m)
                ? m
                : ThemeMode.Auto;
        }
        catch (IOException) { return ThemeMode.Auto; }
        catch (UnauthorizedAccessException) { return ThemeMode.Auto; }
    }

    /// <summary>Replaces the palette dictionary (first merged dictionary of App.xaml). Every colour in the
    /// window uses DynamicResource, so the whole UI follows at once.</summary>
    private static void SwapPalette(ThemeMode effective)
    {
        if (Application.Current is not { } app) return;
        var merged = app.Resources.MergedDictionaries;
        var palette = new ResourceDictionary { Source = new Uri($"{PaletteMarker}{effective}.xaml", UriKind.Relative) };
        int index = -1;
        for (int i = 0; i < merged.Count; i++)
        {
            if (merged[i].Source?.OriginalString.Contains(PaletteMarker, StringComparison.Ordinal) == true)
            {
                index = i;
                break;
            }
        }
        if (index >= 0) merged[index] = palette;
        else merged.Insert(0, palette);
        Changed?.Invoke(null, EventArgs.Empty);
    }

    private static bool WindowsUsesLightTheme()
    {
        try
        {
            using var key = Registry.CurrentUser.OpenSubKey(@"Software\Microsoft\Windows\CurrentVersion\Themes\Personalize");
            return key?.GetValue("AppsUseLightTheme") is int value && value == 1;
        }
        catch (System.Security.SecurityException) { return false; }
    }
}
