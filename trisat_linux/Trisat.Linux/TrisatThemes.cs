using Avalonia;
using Avalonia.Styling;

namespace Trisat.Linux;

/// <summary>Theme chosen by the user: Auto follows the system, Night is red on black to keep night vision.
/// Same four modes and order as Android (ThemeMode.kt) and iOS (TrisatTheme.swift).</summary>
public enum ThemeMode { Auto, Day, Dark, Night }

public static class TrisatThemes
{
    /// <summary>Red on black. Inherits Dark, so Fluent controls use their dark templates.</summary>
    public static readonly ThemeVariant Night = new("Night", ThemeVariant.Dark);

    private static string SettingsPath => Path.Combine(
        Environment.GetFolderPath(Environment.SpecialFolder.ApplicationData), "trisat", "theme");

    public static ThemeMode Current { get; private set; } = ThemeMode.Auto;

    public static ThemeMode Next(ThemeMode mode) => (ThemeMode)(((int)mode + 1) % 4);

    public static ThemeVariant VariantFor(ThemeMode mode) => mode switch
    {
        ThemeMode.Day => ThemeVariant.Light,
        ThemeMode.Dark => ThemeVariant.Dark,
        ThemeMode.Night => Night,
        _ => ThemeVariant.Default
    };

    /// <summary>Applies the mode to the whole app and remembers it for the next start.</summary>
    public static void Apply(ThemeMode mode, bool save = true)
    {
        Current = mode;
        if (Application.Current is { } app)
            app.RequestedThemeVariant = VariantFor(mode);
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
    }
}
