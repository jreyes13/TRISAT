using System.ComponentModel;
using System.Runtime.InteropServices;
using System.Windows;
using System.Windows.Input;
using System.Windows.Interop;
using Trisat.Win.ViewModels;

namespace Trisat.Win;

public partial class MainWindow : Window
{
    private const int DwmwaUseImmersiveDarkMode = 20;
    private const int DwmwaUseImmersiveDarkModeBefore20H1 = 19;

    private readonly MainViewModel _viewModel;
    private bool _isBorderlessFullscreen;

    [DllImport("dwmapi.dll", PreserveSig = true)]
    private static extern int DwmSetWindowAttribute(IntPtr hwnd, int attr, ref int attrValue, int attrSize);

    public MainWindow()
    {
        InitializeComponent();
        _viewModel = new MainViewModel(Dispatcher);
        DataContext = _viewModel;
        KeyDown += OnWindowKeyDown;
        ThemeButton.Content = $"Theme: {TrisatThemes.Current}";
        TrisatThemes.Changed += OnThemeChanged;
    }

    private void OnThemeClick(object sender, RoutedEventArgs e)
    {
        TrisatThemes.Apply(TrisatThemes.Next(TrisatThemes.Current));
        ThemeButton.Content = $"Theme: {TrisatThemes.Current}";
    }

    /// <summary>Badges re-read their colours and the title bar follows the palette (light only in Day).</summary>
    private void OnThemeChanged(object? sender, EventArgs e)
    {
        _viewModel.OnThemeChanged();
        UpdateTitleBar();
    }

    protected override void OnSourceInitialized(EventArgs e)
    {
        base.OnSourceInitialized(e);
        UpdateTitleBar();
    }

    private void UpdateTitleBar()
    {
        try
        {
            var hwnd = new WindowInteropHelper(this).Handle;
            if (hwnd == IntPtr.Zero) return;

            int useDark = TrisatThemes.Effective == ThemeMode.Day ? 0 : 1;
            if (DwmSetWindowAttribute(hwnd, DwmwaUseImmersiveDarkMode, ref useDark, sizeof(int)) != 0)
            {
                _ = DwmSetWindowAttribute(hwnd, DwmwaUseImmersiveDarkModeBefore20H1, ref useDark, sizeof(int));
            }
        }
        catch
        {
            // Ignore on unsupported Windows builds
        }
    }

    private void OnWindowKeyDown(object sender, KeyEventArgs e)
    {
        if (e.Key == Key.F11)
        {
            ToggleFullscreen();
            e.Handled = true;
        }
        else if (e.Key == Key.Escape && _isBorderlessFullscreen)
        {
            ToggleFullscreen();
            e.Handled = true;
        }
    }

    private void OnToggleFullscreenClick(object sender, RoutedEventArgs e)
    {
        ToggleFullscreen();
    }

    private void ToggleFullscreen()
    {
        if (_isBorderlessFullscreen)
        {
            _isBorderlessFullscreen = false;
            WindowStyle = WindowStyle.SingleBorderWindow;
            ResizeMode = ResizeMode.CanResize;
            WindowState = WindowState.Maximized;
            FullscreenButton.Content = "Fullscreen (F11)";
        }
        else
        {
            _isBorderlessFullscreen = true;
            WindowState = WindowState.Normal;
            WindowStyle = WindowStyle.None;
            ResizeMode = ResizeMode.NoResize;
            WindowState = WindowState.Maximized;
            FullscreenButton.Content = "Exit Fullscreen (Esc)";
        }
    }

    protected override void OnClosing(CancelEventArgs e)
    {
        TrisatThemes.Changed -= OnThemeChanged;
        _viewModel.Dispose();
        base.OnClosing(e);
    }
}
