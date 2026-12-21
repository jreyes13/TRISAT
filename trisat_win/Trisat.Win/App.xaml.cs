using System.Windows;

namespace Trisat.Win;

public partial class App : Application
{
    protected override void OnStartup(StartupEventArgs e)
    {
        // Before the main window is created, so it opens with the saved palette
        TrisatThemes.Apply(TrisatThemes.LoadSaved(), save: false);
        base.OnStartup(e);
    }
}
