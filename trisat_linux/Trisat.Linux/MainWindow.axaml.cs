using Avalonia.Controls;
using Avalonia.Input;
using Avalonia.Interactivity;
using Avalonia.Platform.Storage;
using Trisat.Linux.ViewModels;

namespace Trisat.Linux;

public partial class MainWindow : Window, IDesktopInteractionHost
{
    private readonly MainViewModel _viewModel;
    private bool _isFullscreen;

    public MainWindow()
    {
        InitializeComponent();
        _viewModel = new MainViewModel(desktopHost: this);
        DataContext = _viewModel;
        KeyDown += OnWindowKeyDown;
        ThemeButton.Content = $"Theme: {TrisatThemes.Current}";
        Opened += OnOpenedForSnapshot;
    }

    /// <summary>
    /// Development aid: with TRISAT_SNAPSHOT=/path/file.png the window saves a PNG of itself after a few
    /// seconds and closes. TRISAT_SNAPSHOT_TAB picks the tab (0-based), TRISAT_SNAPSHOT_SIZE sets "WxH",
    /// TRISAT_SNAPSHOT_THEME a theme (not saved), TRISAT_SNAPSHOT_MODE the receiver mode index and TRISAT_SNAPSHOT_TEST=1 starts the simulated test stream.
    /// Used to check layouts without screen-recording permission.
    /// </summary>
    private async void OnOpenedForSnapshot(object? sender, EventArgs e)
    {
        var path = Environment.GetEnvironmentVariable("TRISAT_SNAPSHOT");
        if (string.IsNullOrWhiteSpace(path)) return;
        var size = Environment.GetEnvironmentVariable("TRISAT_SNAPSHOT_SIZE");
        if (size?.Split('x') is [var w, var h] && double.TryParse(w, out var width) && double.TryParse(h, out var height))
        {
            WindowState = WindowState.Normal;
            Width = width;
            Height = height;
        }
        if (int.TryParse(Environment.GetEnvironmentVariable("TRISAT_SNAPSHOT_TAB"), out var tab))
            MainTabs.SelectedIndex = tab;
        if (Enum.TryParse<ThemeMode>(Environment.GetEnvironmentVariable("TRISAT_SNAPSHOT_THEME"), out var theme))
        {
            TrisatThemes.Apply(theme, save: false);
            ThemeButton.Content = $"Theme: {TrisatThemes.Current}";
        }
        if (int.TryParse(Environment.GetEnvironmentVariable("TRISAT_SNAPSHOT_MODE"), out var mode))
            _viewModel.SelectedModeIndex = mode;
        if (Environment.GetEnvironmentVariable("TRISAT_SNAPSHOT_TEST") == "1")
            _viewModel.ToggleTestStreamCommand.Execute(null);
        await Task.Delay(8000);
        var pixelSize = new Avalonia.PixelSize((int)Bounds.Width, (int)Bounds.Height);
        using var bitmap = new Avalonia.Media.Imaging.RenderTargetBitmap(pixelSize);
        UpdateLayout();
        bitmap.Render(this);
        bitmap.Save(path);
        Close();
    }

    private void OnWindowKeyDown(object? sender, KeyEventArgs e)
    {
        if (e.Key == Key.F11)
        {
            ToggleFullscreen();
            e.Handled = true;
        }
        else if (e.Key == Key.Escape && _isFullscreen)
        {
            ToggleFullscreen();
            e.Handled = true;
        }
    }

    private void OnThemeClick(object? sender, RoutedEventArgs e)
    {
        TrisatThemes.Apply(TrisatThemes.Next(TrisatThemes.Current));
        ThemeButton.Content = $"Theme: {TrisatThemes.Current}";
    }

    private void OnToggleFullscreenClick(object? sender, RoutedEventArgs e)
    {
        ToggleFullscreen();
    }

    private void ToggleFullscreen()
    {
        if (_isFullscreen)
        {
            _isFullscreen = false;
            WindowState = WindowState.Maximized;
            FullscreenButton.Content = "Fullscreen (F11)";
        }
        else
        {
            _isFullscreen = true;
            WindowState = WindowState.FullScreen;
            FullscreenButton.Content = "Exit Fullscreen (Esc)";
        }
    }

    protected override void OnClosing(WindowClosingEventArgs e)
    {
        _viewModel.Dispose();
        base.OnClosing(e);
    }

    public async Task SetClipboardTextAsync(string text)
    {
        var clipboard = TopLevel.GetTopLevel(this)?.Clipboard;
        if (clipboard is not null)
            await clipboard.SetTextAsync(text);
    }

    public async Task<string?> PickOpenFileAsync(string title, string[] patterns)
    {
        var storage = StorageProvider;
        if (!storage.CanOpen) return null;

        var files = await storage.OpenFilePickerAsync(new FilePickerOpenOptions
        {
            Title = title,
            AllowMultiple = false,
            FileTypeFilter =
            [
                new FilePickerFileType(title) { Patterns = patterns }
            ]
        });

        return files.Count > 0 ? files[0].TryGetLocalPath() : null;
    }

    public async Task<string?> PickSaveFileAsync(string title, string suggestedFileName, string[] patterns)
    {
        var storage = StorageProvider;
        if (!storage.CanSave) return null;

        var file = await storage.SaveFilePickerAsync(new FilePickerSaveOptions
        {
            Title = title,
            SuggestedFileName = suggestedFileName,
            FileTypeChoices =
            [
                new FilePickerFileType(title) { Patterns = patterns }
            ]
        });

        return file?.TryGetLocalPath();
    }

    public async Task<string?> PickFolderAsync(string title)
    {
        var storage = StorageProvider;
        if (!storage.CanPickFolder) return null;

        var folders = await storage.OpenFolderPickerAsync(new FolderPickerOpenOptions
        {
            Title = title,
            AllowMultiple = false
        });

        return folders.Count > 0 ? folders[0].TryGetLocalPath() : null;
    }
}
