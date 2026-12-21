using System.Globalization;
using Trisat.Core.Models;
using Trisat.Core.Rf;

namespace Trisat.Linux.ViewModels;

/// <summary>
/// RTL-SDR interference monitor (rtl_tcp client in Trisat.Core). Independent of the receiver mode: it
/// never feeds the position or the OSNMA status, and only adds an RF verdict to the jamming card.
/// </summary>
public sealed partial class MainViewModel
{
    private readonly RtlTcpInterferenceMonitor _rfMonitor = new();
    private RfMonitorSnapshot _rfSnapshot = RfMonitorSnapshot.Disconnected();
    private RelayCommand? _rfConnectCommand;
    private RelayCommand? _rfDisconnectCommand;
    private RelayCommand? _rfResetBaselineCommand;
    private string _rfHost = "127.0.0.1";
    private string _rfPort = "1234";
    private string _rfGainDb = "40.0";
    private bool _rfBiasTee;
    private string? _rfInputError;

    public string RfHost { get => _rfHost; set => SetProperty(ref _rfHost, value); }
    public string RfPort { get => _rfPort; set => SetProperty(ref _rfPort, value); }
    public string RfGainDb { get => _rfGainDb; set => SetProperty(ref _rfGainDb, value); }
    public bool RfBiasTee { get => _rfBiasTee; set => SetProperty(ref _rfBiasTee, value); }

    public bool IsRfConnected => _rfSnapshot.IsConnected;
    public float[] RfSpectrum => _rfSnapshot.SpectrumDb;
    public string RfLevelText => _rfSnapshot.IsConnected ? _rfSnapshot.Level.Label() : "OFF";
    public RfLevel RfLevel => _rfSnapshot.IsConnected ? _rfSnapshot.Level : RfLevel.Off;
    public string RfStatusText => _rfInputError ?? _rfSnapshot.StatusText;
    public string RfDetailText => string.IsNullOrEmpty(_rfSnapshot.LevelDetail) ? RfStatusText : _rfSnapshot.LevelDetail;

    public string RfValuesText
    {
        get
        {
            var s = _rfSnapshot;
            if (!s.IsConnected || s.PowerDb is not double power) return "No samples yet.";
            string tuner = string.IsNullOrEmpty(s.TunerName) ? "" : $" · {s.TunerName}";
            return string.Create(CultureInfo.InvariantCulture,
                $"Power {power:F1} dB (relative) · clipping {s.ClippingPercent ?? 0:F2} % · {s.SamplesPerSecond / 1e6:F2} MS/s{tuner}");
        }
    }

    public RelayCommand RfConnectCommand => _rfConnectCommand ??= new RelayCommand(ConnectRfMonitor);
    public RelayCommand RfDisconnectCommand => _rfDisconnectCommand ??= new RelayCommand(() => _rfMonitor.Disconnect(), () => IsRfConnected);
    public RelayCommand RfResetBaselineCommand => _rfResetBaselineCommand ??= new RelayCommand(() => _rfMonitor.ResetBaseline(), () => IsRfConnected);

    private void InitRfMonitor()
    {
        _rfMonitor.SnapshotChanged += s => RunOnUi(() => ApplyRfSnapshot(s));
        _rfMonitor.LogMessage += line => RunOnUi(() => AppendSystemLog(line));
    }

    private void ConnectRfMonitor()
    {
        string host = RfHost.Trim();
        bool portOk = int.TryParse(RfPort.Trim(), NumberStyles.Integer, CultureInfo.InvariantCulture, out int port) && port is > 0 and < 65536;
        bool gainOk = double.TryParse(RfGainDb.Trim().Replace(',', '.'), NumberStyles.Float, CultureInfo.InvariantCulture, out double gain) && gain is >= 0 and <= 60;
        _rfInputError = host.Length == 0 ? "Enter the rtl_tcp host."
            : !portOk ? "The port must be 1-65535."
            : !gainOk ? "The gain must be 0-60 dB."
            : null;
        if (_rfInputError is not null)
        {
            OnPropertyChanged(nameof(RfStatusText));
            OnPropertyChanged(nameof(RfDetailText));
            return;
        }
        _rfMonitor.Connect(new RfMonitorSettings(host, port, GainTenthsDb: (int)Math.Round(gain * 10), BiasTee: RfBiasTee));
    }

    private void ApplyRfSnapshot(RfMonitorSnapshot s)
    {
        var old = _rfSnapshot;
        _rfSnapshot = s;
        _rfInputError = null;
        OnPropertyChanged(nameof(IsRfConnected));
        OnPropertyChanged(nameof(RfSpectrum));
        OnPropertyChanged(nameof(RfLevelText));
        OnPropertyChanged(nameof(RfLevel));
        OnPropertyChanged(nameof(RfStatusText));
        OnPropertyChanged(nameof(RfDetailText));
        OnPropertyChanged(nameof(RfValuesText));
        if (old.IsConnected != s.IsConnected)
        {
            RfDisconnectCommand.RaiseCanExecuteChanged();
            RfResetBaselineCommand.RaiseCanExecuteChanged();
        }
        // The jamming card follows level changes, and the figures while the band is not clean.
        if (old.Level != s.Level || old.IsConnected != s.IsConnected || s.Level is RfLevel.Elevated or RfLevel.Interference)
            RefreshThreats();
    }

    private ThreatAssessment WithRfVerdict(ThreatAssessment assessment) => RfThreatOverlay.Apply(assessment, _rfSnapshot);
}
