using System.Collections.Specialized;
using System.Windows;
using System.Windows.Controls;
using System.Windows.Input;
using System.Windows.Media;
using System.Windows.Threading;

namespace Trisat.Win.Controls;

/// <summary>
/// Terminal-style auto-scroll for ListBoxes whose collection appends at the end.
/// Follows the newest item while the view is at the bottom; scrolling up pauses following,
/// scrolling back to the bottom (or clearing the list) resumes it.
/// Usage: controls:AutoScrollBehavior.IsEnabled="True"
/// </summary>
public static class AutoScrollBehavior
{
    public static readonly DependencyProperty IsEnabledProperty =
        DependencyProperty.RegisterAttached("IsEnabled", typeof(bool), typeof(AutoScrollBehavior),
            new PropertyMetadata(false, OnIsEnabledChanged));

    public static bool GetIsEnabled(DependencyObject d) => (bool)d.GetValue(IsEnabledProperty);
    public static void SetIsEnabled(DependencyObject d, bool value) => d.SetValue(IsEnabledProperty, value);

    private static readonly DependencyProperty StateProperty =
        DependencyProperty.RegisterAttached("State", typeof(State), typeof(AutoScrollBehavior));

    private static readonly RoutedEvent[] UserInputEvents =
    [
        UIElement.PreviewMouseWheelEvent,
        UIElement.PreviewMouseDownEvent,
        UIElement.PreviewKeyDownEvent
    ];

    private sealed class State
    {
        public ScrollViewer? Viewer;
        public bool StickToBottom = true;
        public NotifyCollectionChangedEventHandler? CollectionHandler;
        public ScrollChangedEventHandler? ScrollHandler;
        public RoutedEventHandler? InputHandler;
        public DateTime LastUserInput = DateTime.MinValue;
    }

    private static void OnIsEnabledChanged(DependencyObject d, DependencyPropertyChangedEventArgs e)
    {
        if (d is not ListBox listBox) return;

        if ((bool)e.NewValue)
        {
            listBox.Loaded += OnLoaded;
            listBox.Unloaded += OnUnloaded;
            if (listBox.IsLoaded) Attach(listBox);
        }
        else
        {
            listBox.Loaded -= OnLoaded;
            listBox.Unloaded -= OnUnloaded;
            Detach(listBox);
        }
    }

    private static void OnLoaded(object sender, RoutedEventArgs e) => Attach((ListBox)sender);
    private static void OnUnloaded(object sender, RoutedEventArgs e) => Detach((ListBox)sender);

    private static void Attach(ListBox listBox)
    {
        Detach(listBox);

        var state = new State { Viewer = FindScrollViewer(listBox) };

        state.CollectionHandler = (_, args) =>
        {
            if (args.Action == NotifyCollectionChangedAction.Reset)
                state.StickToBottom = true;

            if (state.StickToBottom && listBox.Items.Count > 0)
            {
                // Scroll after layout so the new container exists.
                listBox.Dispatcher.BeginInvoke(DispatcherPriority.Background, () =>
                {
                    if (!state.StickToBottom || listBox.Items.Count == 0) return;
                    if (state.Viewer is not null) state.Viewer.ScrollToEnd();
                    else listBox.ScrollIntoView(listBox.Items[^1]);
                });
            }
        };
        ((INotifyCollectionChanged)listBox.Items).CollectionChanged += state.CollectionHandler;

        if (state.Viewer is not null)
        {
            var viewer = state.Viewer;
            state.InputHandler = (_, _) => state.LastUserInput = DateTime.UtcNow;
            foreach (var ev in UserInputEvents)
                viewer.AddHandler(ev, state.InputHandler, handledEventsToo: true);

            state.ScrollHandler = (_, _) =>
            {
                bool atBottom = viewer.VerticalOffset >= viewer.ScrollableHeight - 0.5;
                bool userScrolling = Mouse.LeftButton == MouseButtonState.Pressed && viewer.IsMouseOver
                                     || (DateTime.UtcNow - state.LastUserInput).TotalMilliseconds < 400;

                if (atBottom)
                    state.StickToBottom = true;          // back at the bottom: follow again
                else if (userScrolling)
                    state.StickToBottom = false;         // user scrolled up to read: stop following
                else if (state.StickToBottom)
                    viewer.ScrollToEnd();                // drift from trimming old lines: correct it
            };
            viewer.ScrollChanged += state.ScrollHandler;

            // Coming back to the tab: jump to the latest line.
            state.Viewer.ScrollToEnd();
        }

        listBox.SetValue(StateProperty, state);
    }

    private static void Detach(ListBox listBox)
    {
        if (listBox.GetValue(StateProperty) is not State state) return;

        if (state.CollectionHandler is not null)
            ((INotifyCollectionChanged)listBox.Items).CollectionChanged -= state.CollectionHandler;
        if (state.Viewer is not null && state.ScrollHandler is not null)
            state.Viewer.ScrollChanged -= state.ScrollHandler;
        if (state.Viewer is not null && state.InputHandler is not null)
        {
            foreach (var ev in UserInputEvents)
                state.Viewer.RemoveHandler(ev, state.InputHandler);
        }

        listBox.ClearValue(StateProperty);
    }

    private static ScrollViewer? FindScrollViewer(DependencyObject root)
    {
        if (root is ScrollViewer sv) return sv;
        for (int i = 0; i < VisualTreeHelper.GetChildrenCount(root); i++)
        {
            var found = FindScrollViewer(VisualTreeHelper.GetChild(root, i));
            if (found is not null) return found;
        }
        return null;
    }
}
