using System.Collections.ObjectModel;
using System.Diagnostics;
using System.Globalization;
using Avalonia.Media;
using Avalonia.Threading;
using Trisat.Core.Engines;
using Trisat.Core.Models;
using Trisat.Core.Parsers;
using Trisat.Core.Services;
using Trisat.Linux.Services;

namespace Trisat.Linux.ViewModels;

/// <summary>
/// Platform UI interaction callbacks (Avalonia TopLevel StorageProvider &amp; Clipboard).
/// </summary>
public interface IDesktopInteractionHost
{
    Task SetClipboardTextAsync(string text);
    Task<string?> PickOpenFileAsync(string title, string[] patterns);
    Task<string?> PickSaveFileAsync(string title, string suggestedFileName, string[] patterns);
    Task<string?> PickFolderAsync(string title);
}

public sealed partial class MainViewModel : ObservableObject, IDisposable
{
    private readonly IDesktopInteractionHost? _desktopHost;
    private readonly bool _useUiDispatcher;
    private readonly TleService _tleService = new();
    private readonly OsnmaEngine _osnmaEngine = new();
    private readonly GstClockService _gstClock = new();
    private readonly OsnmaLiveVerifier _liveOsnma;
    // Audit F37: the same session log as Windows (Core DesktopSessionRecorder), in ~/TRISAT/Logs by default
    private readonly DesktopSessionRecorder _session;
    private readonly TrisatAssistStore _assistStore = new(retentionSeconds: 60);
    private readonly TrisatAssistServer _assistServer;
    private readonly TrisatAssistClient _assistClient = new();
    private readonly ThreatAnalyzer _threatAnalyzer = new();
    private readonly SatelliteStore _satelliteStore = new(TimeSpan.FromSeconds(30));
    private readonly UdpTelemetryService _udpService = new();
    private readonly TcpTelemetryService _tcpService = new();
    private readonly LinuxSerialService _serialService = new();
    private readonly LinuxBleService _bleService = new();
    private readonly LinuxLocationService _locationService = new();
    private readonly TestTelemetryGenerator _testGenerator = new();
    private readonly ProcessBridgeService _sdrProcess = new();
    private readonly ProcessBridgeService _sbfProcess = new();

    private readonly GalileoPvtSolver _pvtSolver = new();
    private readonly DispatcherTimer? _positionTrustTimer;
    private string? _lastAuthPvtReason;

    private IReadOnlyList<TleData> _cachedTles = Array.Empty<TleData>();
    private IReadOnlyList<SatelliteInfo> _externalSatellites = Array.Empty<SatelliteInfo>();
    private GnssPosition? _livePosition;
    private DateTimeOffset? _lastReceiverFixUtc;
    private double? _gstHorizontalErrorMeters;
    private DopMetrics? _gsaDop;
    private int _bitwiseTotalChecked;
    private int _bitwiseMatched;
    private int _bitwiseMismatched;
    private int _bitwiseNoRef;
    private BitwiseCheckResult? _lastBitwiseResult;

    public MainViewModel(IDesktopInteractionHost? desktopHost = null, bool autoStartNetwork = true, bool useUiDispatcher = true,
        string? sessionLogDirectory = null)
    {
        _desktopHost = desktopHost;
        _session = new DesktopSessionRecorder(new SessionLogWriter(sessionLogDirectory, appLabel: "TRISAT Linux"), _gstClock);
        _useUiDispatcher = useUiDispatcher;
        _liveOsnma = new OsnmaLiveVerifier(_gstClock);
        _assistServer = new TrisatAssistServer(_assistStore, _gstClock, _liveOsnma);
        if (useUiDispatcher)
        {
            _positionTrustTimer = new DispatcherTimer { Interval = TimeSpan.FromSeconds(1) };
            _positionTrustTimer.Tick += (_, _) => { DropSilentReceiver(); RefreshPositionTrust(); };
            _positionTrustTimer.Start();
        }
        RepoRootPath = ProcessBridgeService.DiscoverRepositoryRoot() ?? Directory.GetCurrentDirectory();
        PythonExecutable = DetectLinuxPython(RepoRootPath);

        // Initialize commands
        CopyCoordsCommand = new AsyncRelayCommand(CopyCoordinatesAsync, () => EffectivePosition is not null);
        OpenMapsCommand = new RelayCommand(OpenInBrowserMaps, () => EffectivePosition is not null);
        DownloadTleCommand = new AsyncRelayCommand(DownloadTlesAsync);
        ClearNmeaCommand = new RelayCommand(() => NmeaLines.Clear());
        ExportNmeaCommand = new AsyncRelayCommand(ExportNmeaLogAsync, () => NmeaLines.Count > 0);
        ClearInavCommand = new RelayCommand(() => { InavMessages.Clear(); _liveOsnma.Reset(); AuthenticatedFix = null; _lastAuthPvtReason = null; _session.Reset(); ResetBitwiseStats(); RefreshThreats(); });
        RunAnnexASelfTestCommand = new RelayCommand(RunAnnexASelfTest);
        InitRfMonitor();
        ResetThreatSimulationCommand = new RelayCommand(ResetThreatSimulation);
        SyncGstClockCommand = new AsyncRelayCommand(SyncGstClockAsync);
        LoadEuspaXmlKeysCommand = new AsyncRelayCommand(LoadEuspaXmlKeysAsync);
        ToggleAssistServerCommand = new RelayCommand(ToggleAssistServer);
        ToggleAssistClientCommand = new AsyncRelayCommand(ToggleAssistClientAsync);

        RefreshSerialPortsCommand = new RelayCommand(RefreshSerialPorts);
        ToggleSerialConnectionCommand = new RelayCommand(ToggleSerialConnection);
        ConfigureZedF9pCommand = new AsyncRelayCommand(() => _serialService.ConfigureZedF9pAsync());
        FactoryResetZedF9pCommand = new AsyncRelayCommand(() => _serialService.FactoryResetZedF9pAsync());
        SendSxBlueWakeupCommand = new AsyncRelayCommand(() => _serialService.SendSxBlueWakeupAsync());

        ToggleBleScanCommand = new AsyncRelayCommand(ToggleBleScanAsync);
        ConnectBleCommand = new AsyncRelayCommand(ConnectSelectedBleAsync);
        DisconnectBleCommand = new AsyncRelayCommand(() => _bleService.DisconnectAsync());

        ToggleUdpCommand = new RelayCommand(ToggleUdp);
        ToggleTcpCommand = new AsyncRelayCommand(ToggleTcpAsync);
        ToggleTestStreamCommand = new RelayCommand(ToggleTestStream);

        BrowseRepoRootCommand = new AsyncRelayCommand(BrowseRepoRootAsync);
        ToggleSdrCommand = new RelayCommand(ToggleSdrProcess);
        OpenSdrDashboardCommand = new RelayCommand(() => OpenUrl($"http://127.0.0.1:{SdrWebPort}"));

        BrowseSbfFileCommand = new AsyncRelayCommand(async () =>
        {
            var picked = await PickFileAsync("Select Septentrio SBF Recording", ["*.sbf", "*"]);
            if (picked is not null) SbfFilePath = picked;
        });
        BrowseMerkleXmlCommand = new AsyncRelayCommand(async () =>
        {
            var picked = await PickFileAsync("Select MerkleTree.xml", ["*.xml", "*"]);
            if (picked is not null) MerkleTreeXmlPath = picked;
        });
        BrowsePublicKeyXmlCommand = new AsyncRelayCommand(async () =>
        {
            var picked = await PickFileAsync("Select PublicKey.xml", ["*.xml", "*"]);
            if (picked is not null) PublicKeyXmlPath = picked;
        });
        ToggleSbfReplayCommand = new RelayCommand(ToggleSbfReplay);
        OpenSbfViewerCommand = new RelayCommand(() => OpenUrl($"http://127.0.0.1:{SbfReplayPort}"));

        WireServices();
        LoadInitialState(autoStartNetwork);
    }

    private static string DetectLinuxPython(string repoRoot)
    {
        string[] venvCandidates =
        [
            Path.Combine(repoRoot, ".venv", "bin", "python3"),
            Path.Combine(repoRoot, "trisat_sdr", ".venv", "bin", "python3")
        ];
        foreach (var path in venvCandidates)
        {
            if (File.Exists(path))
                return path;
        }
        return "python3";
    }

    // =========================================================================
    // Collections & Lists
    // =========================================================================

    public ObservableCollection<string> NmeaLines { get; } = [];
    public ObservableCollection<GalileoINavMessage> InavMessages { get; } = [];
    public ObservableCollection<string> SystemLogs { get; } = [];
    public ObservableCollection<string> SdrConsoleLines { get; } = [];
    public ObservableCollection<LinuxSerialPortInfo> AvailableSerialPorts { get; } = [];
    public ObservableCollection<DiscoveredBleDevice> DiscoveredBleDevices { get; } = [];

    public IReadOnlyList<ReferenceSitePreset> SitePresets => ReferenceSitePreset.Defaults;
    public IReadOnlyList<int> BaudRates { get; } = [9600, 19200, 38400, 57600, 115200, 230400, 460800];
    public IReadOnlyList<string> SdrBands { get; } = ["GAL_E1", "GAL_E6", "GAL_E5A", "GAL_E5B", "GAL_E5_ALTBOC", "GPS_L1"];

    // =========================================================================
    // Commands
    // =========================================================================

    public AsyncRelayCommand CopyCoordsCommand { get; }
    public RelayCommand OpenMapsCommand { get; }
    public AsyncRelayCommand DownloadTleCommand { get; }
    public RelayCommand ClearNmeaCommand { get; }
    public AsyncRelayCommand ExportNmeaCommand { get; }
    public RelayCommand ClearInavCommand { get; }
    public RelayCommand RunAnnexASelfTestCommand { get; }
    public RelayCommand ResetThreatSimulationCommand { get; }
    public AsyncRelayCommand SyncGstClockCommand { get; }
    public AsyncRelayCommand LoadEuspaXmlKeysCommand { get; }
    public RelayCommand ToggleAssistServerCommand { get; }
    public AsyncRelayCommand ToggleAssistClientCommand { get; }
    public RelayCommand RefreshSerialPortsCommand { get; }
    public RelayCommand ToggleSerialConnectionCommand { get; }
    public AsyncRelayCommand ConfigureZedF9pCommand { get; }
    public AsyncRelayCommand FactoryResetZedF9pCommand { get; }
    public AsyncRelayCommand SendSxBlueWakeupCommand { get; }
    public AsyncRelayCommand ToggleBleScanCommand { get; }
    public AsyncRelayCommand ConnectBleCommand { get; }
    public AsyncRelayCommand DisconnectBleCommand { get; }
    public RelayCommand ToggleUdpCommand { get; }
    public AsyncRelayCommand ToggleTcpCommand { get; }
    public RelayCommand ToggleTestStreamCommand { get; }
    public AsyncRelayCommand BrowseRepoRootCommand { get; }
    public RelayCommand ToggleSdrCommand { get; }
    public RelayCommand OpenSdrDashboardCommand { get; }
    public AsyncRelayCommand BrowseSbfFileCommand { get; }
    public AsyncRelayCommand BrowseMerkleXmlCommand { get; }
    public AsyncRelayCommand BrowsePublicKeyXmlCommand { get; }
    public RelayCommand ToggleSbfReplayCommand { get; }
    public RelayCommand OpenSbfViewerCommand { get; }

    // =========================================================================
    // Core Receiver Mode & Constellation Filters
    // =========================================================================

    private ReceiverMode _selectedMode = ReceiverMode.ExternalHardware;
    public ReceiverMode SelectedMode
    {
        get => _selectedMode;
        set
        {
            if (SetProperty(ref _selectedMode, value))
            {
                OnPropertyChanged(nameof(SelectedModeIndex));
                OnPropertyChanged(nameof(IsSimulationMode));
                OnPropertyChanged(nameof(SkySourceLabel));
                OnPropertyChanged(nameof(MapBadgeText));
                if (value == ReceiverMode.InternalPlusTle)
                    _ = _locationService.StartAsync();
                else
                    _locationService.Stop();
                RefreshAllTelemetryViews();
            }
        }
    }

    public int SelectedModeIndex
    {
        get => (int)SelectedMode;
        set => SelectedMode = (ReceiverMode)Math.Clamp(value, 0, 2);
    }

    public bool IsSimulationMode => SelectedMode == ReceiverMode.TleSimulation;

    private ReferenceSitePreset _selectedSitePreset = ReferenceSitePreset.Defaults[0];
    public ReferenceSitePreset SelectedSitePreset
    {
        get => _selectedSitePreset;
        set
        {
            if (SetProperty(ref _selectedSitePreset, value))
                RefreshAllTelemetryViews();
        }
    }

    private double _timeOffsetHours;
    public double TimeOffsetHours
    {
        get => _timeOffsetHours;
        set
        {
            if (SetProperty(ref _timeOffsetHours, value))
            {
                OnPropertyChanged(nameof(TimeOffsetDisplay));
                RefreshAllTelemetryViews();
            }
        }
    }

    public string TimeOffsetDisplay => FormattableString.Invariant($"{TimeOffsetHours:+0.0;-0.0;0.0} h (±12h)");

    private bool _isGalileoEnabled = true;
    public bool IsGalileoEnabled { get => _isGalileoEnabled; set { if (SetProperty(ref _isGalileoEnabled, value)) RefreshAllTelemetryViews(); } }

    private bool _isGpsEnabled = true;
    public bool IsGpsEnabled { get => _isGpsEnabled; set { if (SetProperty(ref _isGpsEnabled, value)) RefreshAllTelemetryViews(); } }

    private bool _isGlonassEnabled = true;
    public bool IsGlonassEnabled { get => _isGlonassEnabled; set { if (SetProperty(ref _isGlonassEnabled, value)) RefreshAllTelemetryViews(); } }

    private bool _isBeidouEnabled = true;
    public bool IsBeidouEnabled { get => _isBeidouEnabled; set { if (SetProperty(ref _isBeidouEnabled, value)) RefreshAllTelemetryViews(); } }

    // =========================================================================
    // Displayed Satellites, Position, DOP & Matrix Properties
    // =========================================================================

    private IReadOnlyList<SatelliteInfo> _displayedSatellites = Array.Empty<SatelliteInfo>();
    public IReadOnlyList<SatelliteInfo> DisplayedSatellites
    {
        get => _displayedSatellites;
        private set
        {
            if (SetProperty(ref _displayedSatellites, value))
            {
                OnPropertyChanged(nameof(VisibleSatelliteCount));
                OnPropertyChanged(nameof(RingSatellites));
                OnPropertyChanged(nameof(GalileoSummary));
                OnPropertyChanged(nameof(GpsSummary));
                OnPropertyChanged(nameof(GlonassSummary));
                OnPropertyChanged(nameof(BeiDouSummary));
                OnPropertyChanged(nameof(GalileoCount));
                OnPropertyChanged(nameof(GpsCount));
                OnPropertyChanged(nameof(GlonassCount));
                OnPropertyChanged(nameof(BeiDouCount));
            }
        }
    }

    public int VisibleSatelliteCount => DisplayedSatellites.Count;

    /// <summary>Tracked satellites for the ring: TLE-predicted satellites are not tracked signals, so none then.</summary>
    public IReadOnlyList<SatelliteInfo> RingSatellites =>
        SelectedMode == ReceiverMode.ExternalHardware ? DisplayedSatellites : Array.Empty<SatelliteInfo>();
    public int GalileoCount => DisplayedSatellites.Count(s => s.Constellation == GnssConstellation.Galileo);
    public int GpsCount => DisplayedSatellites.Count(s => s.Constellation == GnssConstellation.Gps);
    public int GlonassCount => DisplayedSatellites.Count(s => s.Constellation == GnssConstellation.Glonass);
    public int BeiDouCount => DisplayedSatellites.Count(s => s.Constellation == GnssConstellation.BeiDou);

    public string GalileoSummary => FormatAvgCno(GnssConstellation.Galileo);
    public string GpsSummary => FormatAvgCno(GnssConstellation.Gps);
    public string GlonassSummary => FormatAvgCno(GnssConstellation.Glonass);
    public string BeiDouSummary => FormatAvgCno(GnssConstellation.BeiDou);

    private string FormatAvgCno(GnssConstellation c)
    {
        var list = DisplayedSatellites.Where(s => s.Constellation == c).ToList();
        return list.Count == 0
            ? "Avg C/N0: -- dB-Hz"
            : IsPredictedSky
                ? FormattableString.Invariant($"Est. C/N0: {list.Average(s => s.Cno):F0} dB-Hz")
                : FormattableString.Invariant($"Avg C/N0: {list.Average(s => s.Cno):F1} dB-Hz");
    }

    public GnssPosition? EffectivePosition =>
        _livePosition ?? (SelectedMode == ReceiverMode.TleSimulation
            ? new GnssPosition(
                SelectedSitePreset.Latitude,
                SelectedSitePreset.Longitude,
                SelectedSitePreset.AltitudeMeters,
                FixDescription: $"TLE Simulation Base ({SelectedSitePreset.Name})",
                IsSimulated: true)
            : null);

    public double? MapLatitude => EffectivePosition?.Latitude;
    public double? MapLongitude => EffectivePosition?.Longitude;
    public string MapBadgeText => EffectivePosition?.IsSimulated == true ? "TLE SIM SITE" : "GNSS LIVE";

    public string LocationText => EffectivePosition?.FormattedCoordinates ?? "Waiting for GNSS coordinates...";
    public string AccuracyText => EffectivePosition is null
        ? "Connect /dev/tty* / BlueZ BLE / UDP receiver or select TLE Simulation mode"
        : EffectivePosition.IsSimulated
            ? $"{EffectivePosition.FixDescription} · Alt {EffectivePosition.AltitudeMeters:F0} m MSL"
            : $"Fix: {EffectivePosition.FixDescription} | Sats: {NumSatellitesInFix} | HDOP: {Dop.HdopText} | Alt: {EffectivePosition.AltitudeMeters:F1} m";

    private string _copyStatusText = "DISPLAYED POSITION";
    public string CopyStatusText { get => _copyStatusText; set => SetProperty(ref _copyStatusText, value); }

    public bool IsAwaitingLocation => SelectedMode != ReceiverMode.TleSimulation && _livePosition is null && _externalSatellites.Count == 0;
    public bool IsAwaitingTle => (SelectedMode != ReceiverMode.ExternalHardware || _externalSatellites.Count == 0) && _cachedTles.Count == 0;

    /// <summary>The satellites shown come from the element sets (TLE), not from a receiver.</summary>
    public bool IsPredictedSky => SelectedMode != ReceiverMode.ExternalHardware || _externalSatellites.Count == 0;

    public string SkySourceLabel
    {
        get
        {
            if (SelectedMode == ReceiverMode.ExternalHardware && _externalSatellites.Count > 0)
                return _testGenerator.IsRunning ? "SIMULATED STREAM" : "EXTERNAL TELEMETRY";
            return _cachedTles.Count > 0 ? "PREDICTED TLE SKY" : "NO TLE DATA";
        }
    }

    private DopMetrics _dop = new(null, null, null, null);
    public DopMetrics Dop { get => _dop; private set => SetProperty(ref _dop, value); }

    private string _fixTypeDesc = "Autonomous GNSS";
    public string FixTypeDesc { get => _fixTypeDesc; private set => SetProperty(ref _fixTypeDesc, value); }

    private int _numSatellitesInFix;
    public int NumSatellitesInFix { get => _numSatellitesInFix; private set => SetProperty(ref _numSatellitesInFix, value); }

    private string _dgpsStationId = "N/A";
    public string DgpsStationId { get => _dgpsStationId; private set => SetProperty(ref _dgpsStationId, value); }

    private string _dgpsAge = "N/A";
    public string DgpsAge { get => _dgpsAge; private set => SetProperty(ref _dgpsAge, value); }

    private string _gstRmsError = "N/A";
    public string GstRmsError { get => _gstRmsError; private set => SetProperty(ref _gstRmsError, value); }

    private string _activeSourceHeader = "UDP Bridge Listening (:9090) · Ready for /dev/tty* / BlueZ BLE / SDR";
    public string ActiveSourceHeader { get => _activeSourceHeader; private set => SetProperty(ref _activeSourceHeader, value); }

    private bool _pauseNmeaLog;
    public bool PauseNmeaLog { get => _pauseNmeaLog; set => SetProperty(ref _pauseNmeaLog, value); }

    // =========================================================================
    // Threat Analysis & OSNMA Self-Test
    // =========================================================================

    private bool _simJamming;
    public bool SimJamming { get => _simJamming; set { if (SetProperty(ref _simJamming, value)) RefreshAllTelemetryViews(); } }

    private bool _simSpoofing;
    public bool SimSpoofing { get => _simSpoofing; set { if (SetProperty(ref _simSpoofing, value)) RefreshThreats(); } }

    private bool _simMeaconing;
    public bool SimMeaconing { get => _simMeaconing; set { if (SetProperty(ref _simMeaconing, value)) RefreshThreats(); } }

    private bool _simMacTamper;
    public bool SimMacTamper { get => _simMacTamper; set { if (SetProperty(ref _simMacTamper, value)) RefreshThreats(); } }

    private ThreatAssessment _threatAssessment = null!;
    public ThreatAssessment ThreatAssessment { get => _threatAssessment; private set => SetProperty(ref _threatAssessment, value); }

    private OsnmaSelfTestResult? _annexASelfTestResult;
    public OsnmaSelfTestResult? AnnexASelfTestResult
    {
        get => _annexASelfTestResult;
        private set
        {
            if (SetProperty(ref _annexASelfTestResult, value))
                OnPropertyChanged(nameof(AnnexASelfTestBanner));
        }
    }

    public string AnnexASelfTestBanner => AnnexASelfTestResult is null
        ? "Not executed yet · Click 'Run Annex A Cryptographic Self-Test' to verify ECDSA P-256, TESLA K14→K0 & HMAC tags"
        : AnnexASelfTestResult.Summary;

    // =========================================================================
    // Live OSNMA, Independent GST Clock & Open-Source TRISAT-Assist
    // =========================================================================

    private string _gstClockBanner = "GST Clock: Unsynced (click Sync SNTP / GST Clock)";
    public string GstClockBanner { get => _gstClockBanner; private set => SetProperty(ref _gstClockBanner, value); }

    // Strip under the header: is the position authenticated right now?
    private PositionTrust _positionTrust = new(PositionTrustLevel.NotAuthenticated, "POSITION NOT AUTHENTICATED", "Waiting for a receiver");
    public PositionTrust PositionTrust { get => _positionTrust; private set => SetProperty(ref _positionTrust, value); }

    private PositionTrustColors _positionTrustColors = PositionTrustColors.For(PositionTrustLevel.NotAuthenticated);
    public PositionTrustColors PositionTrustColors { get => _positionTrustColors; private set => SetProperty(ref _positionTrustColors, value); }

    // Galileo-only position from OSNMA-authenticated navigation data
    public AuthenticatedPositionFix? AuthenticatedFix { get; private set; }

    private string _authPvtLocationText = "--";
    public string AuthPvtLocationText { get => _authPvtLocationText; private set => SetProperty(ref _authPvtLocationText, value); }

    private string _authPvtDetailText = "Needs UBX-RXM-RAWX pseudoranges (enabled automatically on ZED-F9P USB) and at least four Galileo satellites with OSNMA-authenticated ephemeris.";
    public string AuthPvtDetailText { get => _authPvtDetailText; private set => SetProperty(ref _authPvtDetailText, value); }

    private string _liveOsnmaBanner = "Live OSNMA: Awaiting the public key files";
    public string LiveOsnmaBanner { get => _liveOsnmaBanner; private set => SetProperty(ref _liveOsnmaBanner, value); }

    private string _bitwiseStatsBanner = "Bitwise Cross-Check: Standby (connect Assisted OSNMA client)";
    public string BitwiseStatsBanner { get => _bitwiseStatsBanner; private set => SetProperty(ref _bitwiseStatsBanner, value); }

    private int _assistServerPort = 8095;
    public int AssistServerPort { get => _assistServerPort; set => SetProperty(ref _assistServerPort, value); }

    private bool _isAssistServerRunning;
    public bool IsAssistServerRunning
    {
        get => _isAssistServerRunning;
        private set
        {
            if (SetProperty(ref _isAssistServerRunning, value))
                OnPropertyChanged(nameof(AssistServerButtonText));
        }
    }
    public string AssistServerButtonText => IsAssistServerRunning ? "Stop Assist Server" : "Start Assist Server";

    private string _assistServerStatusText = "Stopped";
    public string AssistServerStatusText { get => _assistServerStatusText; private set => SetProperty(ref _assistServerStatusText, value); }

    private string _assistClientUrl = "http://127.0.0.1:8095";
    public string AssistClientUrl { get => _assistClientUrl; set => SetProperty(ref _assistClientUrl, value); }

    private bool _isAssistClientConnected;
    public bool IsAssistClientConnected
    {
        get => _isAssistClientConnected;
        private set
        {
            if (SetProperty(ref _isAssistClientConnected, value))
                OnPropertyChanged(nameof(AssistClientButtonText));
        }
    }
    public string AssistClientButtonText => IsAssistClientConnected ? "Disconnect Assist" : "Connect Assist & Bitwise";

    private string _assistClientStatusText = "Disconnected";
    public string AssistClientStatusText { get => _assistClientStatusText; private set => SetProperty(ref _assistClientStatusText, value); }

    // =========================================================================
    // Hardware Controls: Linux TTY Serial, BlueZ BLE, UDP, TCP, Test Stream
    // =========================================================================

    private LinuxSerialPortInfo? _selectedSerialPort;
    public LinuxSerialPortInfo? SelectedSerialPort
    {
        get => _selectedSerialPort;
        set
        {
            if (SetProperty(ref _selectedSerialPort, value) && value is not null)
                SelectedBaudRate = value.RecommendedBaudRate;
        }
    }

    private int _selectedBaudRate = 115200;
    public int SelectedBaudRate { get => _selectedBaudRate; set => SetProperty(ref _selectedBaudRate, value); }

    private bool _autoInitZedF9p = true;
    public bool AutoInitZedF9p { get => _autoInitZedF9p; set => SetProperty(ref _autoInitZedF9p, value); }

    private bool _relaySerialToUdp;
    public bool RelaySerialToUdp
    {
        get => _relaySerialToUdp;
        set
        {
            if (SetProperty(ref _relaySerialToUdp, value))
                _serialService.RelayToUdp9090 = value;
        }
    }

    private bool _isSerialConnected;
    public bool IsSerialConnected
    {
        get => _isSerialConnected;
        private set
        {
            if (SetProperty(ref _isSerialConnected, value))
                OnPropertyChanged(nameof(SerialConnectButtonText));
        }
    }
    public string SerialConnectButtonText => IsSerialConnected ? "Disconnect TTY Port" : "Connect TTY Port";

    private string _serialStatusText = "Disconnected";
    public string SerialStatusText { get => _serialStatusText; private set => SetProperty(ref _serialStatusText, value); }

    private DiscoveredBleDevice? _selectedBleDevice;
    public DiscoveredBleDevice? SelectedBleDevice { get => _selectedBleDevice; set => SetProperty(ref _selectedBleDevice, value); }

    private bool _isBleScanning;
    public bool IsBleScanning
    {
        get => _isBleScanning;
        private set
        {
            if (SetProperty(ref _isBleScanning, value))
                OnPropertyChanged(nameof(BleScanButtonText));
        }
    }
    public string BleScanButtonText => IsBleScanning ? "Stop BLE Scan" : "Scan BlueZ BLE";

    private bool _isBleConnected;
    public bool IsBleConnected { get => _isBleConnected; private set => SetProperty(ref _isBleConnected, value); }

    private string _bleStatusText = "Disconnected";
    public string BleStatusText { get => _bleStatusText; private set => SetProperty(ref _bleStatusText, value); }

    private int _udpPort = 9090;
    public int UdpPort { get => _udpPort; set => SetProperty(ref _udpPort, value); }

    private bool _isUdpListening;
    public bool IsUdpListening
    {
        get => _isUdpListening;
        private set
        {
            if (SetProperty(ref _isUdpListening, value))
                OnPropertyChanged(nameof(UdpButtonText));
        }
    }
    public string UdpButtonText => IsUdpListening ? "Stop UDP Listener" : "Start UDP Listener";

    private string _udpStatusText = "Disconnected";
    public string UdpStatusText { get => _udpStatusText; private set => SetProperty(ref _udpStatusText, value); }

    private long _udpPacketCount;
    public long UdpPacketCount { get => _udpPacketCount; private set => SetProperty(ref _udpPacketCount, value); }

    private string _tcpHost = "127.0.0.1";
    public string TcpHost { get => _tcpHost; set => SetProperty(ref _tcpHost, value); }

    private int _tcpPort = 5006;
    public int TcpPort { get => _tcpPort; set => SetProperty(ref _tcpPort, value); }

    private bool _isTcpConnected;
    public bool IsTcpConnected
    {
        get => _isTcpConnected;
        private set
        {
            if (SetProperty(ref _isTcpConnected, value))
                OnPropertyChanged(nameof(TcpButtonText));
        }
    }
    public string TcpButtonText => IsTcpConnected ? "Disconnect TCP" : "Connect TRISAT-SDR TCP";

    private string _tcpStatusText = "Disconnected";
    public string TcpStatusText { get => _tcpStatusText; private set => SetProperty(ref _tcpStatusText, value); }

    private bool _isTestStreamRunning;
    public bool IsTestStreamRunning
    {
        get => _isTestStreamRunning;
        private set
        {
            if (SetProperty(ref _isTestStreamRunning, value))
                OnPropertyChanged(nameof(TestStreamButtonText));
        }
    }
    public string TestStreamButtonText => IsTestStreamRunning ? "Stop Simulated Stream" : "Start Simulated Stream (Test)";

    // =========================================================================
    // TLE Status
    // =========================================================================

    private string _tleStatusText = "No TLE orbits loaded · Click Download";
    public string TleStatusText { get => _tleStatusText; private set => SetProperty(ref _tleStatusText, value); }

    private string _tleLastDownloadText = "Never downloaded";
    public string TleLastDownloadText { get => _tleLastDownloadText; private set => SetProperty(ref _tleLastDownloadText, value); }

    private string _tleCountsSummary = "Galileo: 0 | GPS: 0 | GLONASS: 0 | BeiDou: 0";
    public string TleCountsSummary { get => _tleCountsSummary; private set => SetProperty(ref _tleCountsSummary, value); }

    // =========================================================================
    // TRISAT-SDR & Septentrio SBF Replay Launcher
    // =========================================================================

    private string _repoRootPath = string.Empty;
    public string RepoRootPath { get => _repoRootPath; set => SetProperty(ref _repoRootPath, value); }

    private string _pythonExecutable = "python3";
    public string PythonExecutable { get => _pythonExecutable; set => SetProperty(ref _pythonExecutable, value); }

    private string _sdrBand1 = "GAL_E1";
    public string SdrBand1 { get => _sdrBand1; set => SetProperty(ref _sdrBand1, value); }

    private string _sdrBand2 = "GAL_E6";
    public string SdrBand2 { get => _sdrBand2; set => SetProperty(ref _sdrBand2, value); }

    private bool _sdrSingleMode;
    public bool SdrSingleMode { get => _sdrSingleMode; set => SetProperty(ref _sdrSingleMode, value); }

    private bool _sdrEmitLegacySimulation;
    public bool SdrEmitLegacySimulation { get => _sdrEmitLegacySimulation; set => SetProperty(ref _sdrEmitLegacySimulation, value); }

    private int _sdrWebPort = 8085;
    public int SdrWebPort { get => _sdrWebPort; set => SetProperty(ref _sdrWebPort, value); }

    private bool _isSdrRunning;
    public bool IsSdrRunning
    {
        get => _isSdrRunning;
        private set
        {
            if (SetProperty(ref _isSdrRunning, value))
                OnPropertyChanged(nameof(SdrButtonText));
        }
    }
    public string SdrButtonText => IsSdrRunning ? "Stop TRISAT-SDR" : "Launch TRISAT-SDR";

    private string _sdrStatusText = "Stopped";
    public string SdrStatusText { get => _sdrStatusText; private set => SetProperty(ref _sdrStatusText, value); }

    private string _sbfFilePath = string.Empty;
    public string SbfFilePath { get => _sbfFilePath; set => SetProperty(ref _sbfFilePath, value); }

    private string _merkleTreeXmlPath = string.Empty;
    public string MerkleTreeXmlPath { get => _merkleTreeXmlPath; set => SetProperty(ref _merkleTreeXmlPath, value); }

    private string _publicKeyXmlPath = string.Empty;
    public string PublicKeyXmlPath { get => _publicKeyXmlPath; set => SetProperty(ref _publicKeyXmlPath, value); }

    private string _osnmaLibPath = string.Empty;
    public string OsnmaLibPath { get => _osnmaLibPath; set => SetProperty(ref _osnmaLibPath, value); }

    private int _sbfReplayPort = 8090;
    public int SbfReplayPort { get => _sbfReplayPort; set => SetProperty(ref _sbfReplayPort, value); }

    private bool _isSbfReplayRunning;
    public bool IsSbfReplayRunning
    {
        get => _isSbfReplayRunning;
        private set
        {
            if (SetProperty(ref _isSbfReplayRunning, value))
                OnPropertyChanged(nameof(SbfReplayButtonText));
        }
    }
    public string SbfReplayButtonText => IsSbfReplayRunning ? "Stop SBF Replay" : "Launch SBF Replay Viewer";

    private string _sbfStatusText = "Stopped";
    public string SbfStatusText { get => _sbfStatusText; private set => SetProperty(ref _sbfStatusText, value); }

    // =========================================================================
    // Initialization & Wiring
    // =========================================================================

    private void WireServices()
    {
        _udpService.StatusChanged += status => RunOnUi(() =>
        {
            UdpStatusText = status;
            IsUdpListening = _udpService.IsListening;
            UpdateActiveSourceHeader();
        });
        _udpService.LineReceived += (line, ep) => RunOnUi(() =>
        {
            UdpPacketCount = _udpService.PacketsReceived;
            IngestTelemetryLine(line, $"UDP {ep.Address}:{ep.Port}");
        });
        _udpService.RawBinaryReceived += (bytes, ep) => RunOnUi(() =>
        {
            UdpPacketCount = _udpService.PacketsReceived;
            // Audit F25: the bridge only carries bytes; check the whole frame before using any of it
            var verdict = TransportIntake.CheckUbxFrame(bytes);
            if (verdict is TransportVerdict.Partial or TransportVerdict.BadChecksum)
            {
                NoteRejectedTransport($"UDP {ep}", verdict, $"{bytes.Length}-byte UBX datagram");
                return;
            }
            if (verdict != TransportVerdict.Accepted)
            {
                // Not UBX (for example SXblue binary from sxblue_reader.py): shown, never used
                AppendSystemLog($"[UDP RAW {ep}] {bytes.Length} bytes: {Convert.ToHexString(bytes.AsSpan(0, Math.Min(16, bytes.Length)))}...");
                return;
            }
            if (bytes[2] == UbxRawxParser.MsgClass && bytes[3] == UbxRawxParser.MsgId)
            {
                if (IsSerialConnected) return; // the serial receiver already supplies RAWX; never mix two receivers
                var epoch = UbxRawxParser.TryParse(bytes, DateTimeOffset.UtcNow);
                if (epoch is not null) HandleRawxEpoch(epoch, bytes);
                return;
            }
            var decoded = UbxF9pStream.TryDecodeGalileoSfrbx(bytes);
            if (decoded.HasValue)
            {
                AddInavMessage(decoded.Value.Message);
                AppendNmeaLine(decoded.Value.GalinavSentence);
            }
            else
            {
                AppendSystemLog($"[UDP RAW {ep}] {bytes.Length} bytes: {Convert.ToHexString(bytes.AsSpan(0, Math.Min(16, bytes.Length)))}...");
            }
        });

        _tcpService.StatusChanged += status => RunOnUi(() =>
        {
            TcpStatusText = status;
            IsTcpConnected = _tcpService.IsConnected;
            UpdateActiveSourceHeader();
        });
        _tcpService.LineReceived += line => RunOnUi(() => IngestTelemetryLine(line, $"TCP {_tcpService.RemoteEndpoint}"));

        _serialService.ConnectionChanged += (connected, name) => RunOnUi(() =>
        {
            IsSerialConnected = connected;
            SerialStatusText = connected ? $"Connected: {name}" : name;
            UpdateActiveSourceHeader();
        });
        _serialService.LogMessage += msg => RunOnUi(() => AppendSystemLog(msg));
        _serialService.NmeaLineReceived += line => RunOnUi(() => IngestTelemetryLine(line, _serialService.ConnectedPortName));
        _serialService.InavFrameReceived += msg => RunOnUi(() => AddInavMessage(msg));
        _serialService.RawxReceived += (epoch, raw) => RunOnUi(() => HandleRawxEpoch(epoch, raw));

        _bleService.DevicesUpdated += devices => RunOnUi(() =>
        {
            var prevPath = SelectedBleDevice?.ObjectPath;
            DiscoveredBleDevices.Clear();
            foreach (var d in devices) DiscoveredBleDevices.Add(d);
            if (prevPath is not null)
                SelectedBleDevice = DiscoveredBleDevices.FirstOrDefault(d => d.ObjectPath == prevPath);
            else if (SelectedBleDevice is null && DiscoveredBleDevices.Count > 0)
                SelectedBleDevice = DiscoveredBleDevices[0];
        });
        _bleService.ConnectionChanged += (connected, name) => RunOnUi(() =>
        {
            IsBleConnected = connected;
            BleStatusText = connected ? $"Connected: {name}" : "Disconnected";
            UpdateActiveSourceHeader();
        });
        _bleService.LogMessage += msg => RunOnUi(() => AppendSystemLog(msg));
        _bleService.TelemetryLineReceived += line => RunOnUi(() => IngestTelemetryLine(line, $"BLE {_bleService.ConnectedDeviceName}"));

        _locationService.PositionUpdated += pos => RunOnUi(() =>
        {
            if (SelectedMode == ReceiverMode.InternalPlusTle || _livePosition is null)
            {
                _livePosition = pos;
                FixTypeDesc = pos.FixDescription;
                RefreshAllTelemetryViews();
            }
        });
        _locationService.StatusMessage += msg => RunOnUi(() => AppendSystemLog($"[LinuxLocation] {msg}"));

        _testGenerator.SentenceGenerated += sentence => RunOnUi(() => IngestTelemetryLine(sentence, "Test Stream (Simulated)", forceSimulated: true));

        _sdrProcess.OutputReceived += line => RunOnUi(() => AppendSdrConsole(line));
        _sdrProcess.StateChanged += (running, status) => RunOnUi(() =>
        {
            IsSdrRunning = running;
            SdrStatusText = status;
        });

        _sbfProcess.OutputReceived += line => RunOnUi(() => AppendSdrConsole(line));
        _sbfProcess.StateChanged += (running, status) => RunOnUi(() =>
        {
            IsSbfReplayRunning = running;
            SbfStatusText = status;
        });

        _assistServer.StatusChanged += status => RunOnUi(() =>
        {
            IsAssistServerRunning = _assistServer.IsRunning;
            AssistServerStatusText = status;
        });
        _assistServer.LogMessage += msg => RunOnUi(() => AppendSystemLog(msg));
    }

    private void LoadInitialState(bool autoStartNetwork)
    {
        var cached = _tleService.LoadCached();
        if (cached is not null && cached.Elements.Count > 0)
            ApplyTleSnapshot(cached);

        RefreshSerialPorts();
        if (autoStartNetwork)
            _udpService.Start(UdpPort);
        RefreshAllTelemetryViews();
        AppendSystemLog("[TRISAT] Native Linux GNSS Cockpit initialized (Ubuntu / X11 & Wayland).");
        AppendSystemLog(_session.StartupLine);
    }

    // =========================================================================
    // Telemetry Ingestion Pipeline (NMEA 0183 + TRISAT JSON)
    // =========================================================================

    private long _rejectedTransportCount;

    /// <summary>Transport input dropped by <see cref="TransportIntake"/>; logged for the first 5, then every 100th.</summary>
    public long RejectedTransportCount => _rejectedTransportCount;

    private void NoteRejectedTransport(string source, TransportVerdict verdict, string what)
    {
        _rejectedTransportCount++;
        if (_rejectedTransportCount <= 5 || _rejectedTransportCount % 100 == 0)
            AppendSystemLog($"[{source}] Dropped ({verdict}): {what} · {_rejectedTransportCount} dropped so far");
    }

    public void IngestTelemetryLine(string line, string sourceName, bool forceSimulated = false)
    {
        AppendNmeaLine(line);

        // Audit F25: a $ sentence is used only with a valid checksum, whatever transport carried it
        var verdict = TransportIntake.CheckLine(line);
        if (verdict is TransportVerdict.MissingChecksum or TransportVerdict.BadChecksum)
        {
            NoteRejectedTransport(sourceName, verdict, line.Length > 24 ? line[..24] + "..." : line);
            return;
        }

        // Galileo pseudoranges relayed over Wi-Fi by the ESP32 bridge ($PTRSRAWX,<hex RAWX payload>*HH)
        if (line.StartsWith("$PTRSRAWX,", StringComparison.Ordinal))
        {
            if (forceSimulated || IsSerialConnected) return; // never mix two receivers
            var relayEpoch = TransportIntake.TryParseRawxRelay(line, DateTimeOffset.UtcNow, out var relayPayload);
            if (relayEpoch is null) NoteRejectedTransport(sourceName, TransportVerdict.Partial, "$PTRSRAWX payload");
            else HandleRawxEpoch(relayEpoch, relayPayload!);
            return;
        }

        if (line.StartsWith('{'))
        {
            var json = TrisatJsonParser.TryParse(line);
            if (json is null) return;

            bool isSim = forceSimulated || json.IsSimulated;
            if (json.Position is not null)
            {
                _livePosition = json.Position with { IsSimulated = isSim };
                FixTypeDesc = _livePosition.FixDescription;
            }
            if (json.Dop is not null)
                _gsaDop = json.Dop;

            if (json.Satellites is { Count: > 0 })
                _externalSatellites = _satelliteStore.UpsertRange(json.Satellites);

            if (json.InavMessage is not null)
                AddInavMessage(json.InavMessage with { IsSimulated = isSim });

            if (!string.IsNullOrWhiteSpace(json.EmbeddedNmeaLine))
                IngestNmeaSentence(json.EmbeddedNmeaLine, isSim);

            RefreshAllTelemetryViews();
            return;
        }

        if (line.StartsWith('$'))
        {
            IngestNmeaSentence(line, forceSimulated);
            RefreshAllTelemetryViews();
        }
    }

    private void IngestNmeaSentence(string line, bool isSimulated)
    {
        var gga = NmeaParser.TryParseGga(line);
        if (gga is not null)
        {
            _livePosition = gga with { IsSimulated = isSimulated || gga.IsSimulated };
            if (!_livePosition.IsSimulated)
                _lastReceiverFixUtc = DateTimeOffset.UtcNow;
            FixTypeDesc = _livePosition.FixDescription;
            NumSatellitesInFix = gga.SatellitesInFix;
            DgpsAge = gga.DgpsAge;
            DgpsStationId = gga.DgpsStationId;
            return;
        }

        var gst = NmeaParser.TryParseGst(line);
        if (gst is not null)
        {
            GstRmsError = gst.RmsError;
            _gstHorizontalErrorMeters = gst.HorizontalErrorMeters;
            return;
        }

        var rmc = NmeaParser.TryParseRmc(line);
        if (rmc is not null)
        {
            SpeedMps = rmc.SpeedMps;
            CourseDeg = rmc.CourseDeg;
            return;
        }

        var gsa = NmeaParser.TryParseGsa(line);
        if (gsa is not null)
        {
            _gsaDop = new DopMetrics(gsa.Pdop, gsa.Hdop, gsa.Vdop, null);
            return;
        }

        var gsvSats = NmeaParser.TryParseGsv(line);
        if (gsvSats.Count > 0)
        {
            _externalSatellites = _satelliteStore.UpsertRange(gsvSats);
            return;
        }

        var nav = NmeaParser.TryParseNavigationSentence(line, isSimulated);
        if (nav is not null)
            AddInavMessage(nav);
    }

    // =========================================================================
    // View Refresh & Derived Calculations
    // =========================================================================

    /// <summary>A receiver silent for the retention time of the store no longer counts as reception.</summary>
    private void DropSilentReceiver()
    {
        if (_externalSatellites.Count == 0 || _satelliteStore.GetActive().Count > 0) return;
        ForgetReceivedSatellites();
        RefreshAllTelemetryViews();
    }

    private void ForgetReceivedSatellites()
    {
        _satelliteStore.Clear();
        _externalSatellites = Array.Empty<SatelliteInfo>();
        _gsaDop = null;
        _gstHorizontalErrorMeters = null;
        GstRmsError = "N/A";
    }

    /// <summary>Origin of <see cref="DisplayedSatellites"/>: a predicted or simulated sky is never judged as reception.</summary>
    private SkySource _skySource = SkySource.Received;

    private void RefreshAllTelemetryViews()
    {
        IReadOnlyList<SatelliteInfo> rawSats;
        if (SelectedMode == ReceiverMode.ExternalHardware && _externalSatellites.Count > 0)
        {
            rawSats = _externalSatellites;
            _skySource = IsTestStreamRunning ? SkySource.Simulated : SkySource.Received;
        }
        else if (_cachedTles.Count > 0 && EffectivePosition is not null)
        {
            double offset = SelectedMode == ReceiverMode.TleSimulation ? TimeOffsetHours : 0.0;
            rawSats = OrbitPropagator.PropagateToSkyplot(
                _cachedTles, offset, EffectivePosition.Latitude, EffectivePosition.Longitude);
            _skySource = SkySource.Predicted;
        }
        else
        {
            rawSats = Array.Empty<SatelliteInfo>();
            _skySource = SkySource.Received;
        }

        var filtered = rawSats.Where(s => s.Constellation switch
        {
            GnssConstellation.Galileo => IsGalileoEnabled,
            GnssConstellation.Gps => IsGpsEnabled,
            GnssConstellation.Glonass => IsGlonassEnabled,
            GnssConstellation.BeiDou => IsBeidouEnabled,
            _ => true
        });

        if (SimJamming)
            filtered = filtered.Select(s => s with { Cno = Math.Max(12, s.Cno - 22) });

        DisplayedSatellites = filtered.ToList();

        var computedDop = OrbitPropagator.CalculateDop(DisplayedSatellites);
        Dop = _gsaDop is { Pdop: not null } or { Hdop: not null }
            ? new DopMetrics(
                _gsaDop.Pdop ?? computedDop.Pdop,
                _gsaDop.Hdop ?? computedDop.Hdop,
                _gsaDop.Vdop ?? computedDop.Vdop,
                computedDop.Gdop)
            : computedDop;

        OnPropertyChanged(nameof(EffectivePosition));
        OnPropertyChanged(nameof(MapLatitude));
        OnPropertyChanged(nameof(MapLongitude));
        OnPropertyChanged(nameof(MapBadgeText));
        OnPropertyChanged(nameof(LocationText));
        OnPropertyChanged(nameof(AccuracyText));
        OnPropertyChanged(nameof(IsAwaitingLocation));
        OnPropertyChanged(nameof(IsAwaitingTle));
        OnPropertyChanged(nameof(SkySourceLabel));
        CopyCoordsCommand.RaiseCanExecuteChanged();
        OpenMapsCommand.RaiseCanExecuteChanged();

        RefreshThreats();
    }

    /// <summary>Is the position authenticated right now? Refreshed every second so an old fix never stays green.</summary>
    private void RefreshPositionTrust()
    {
        string? unavailable = SelectedMode switch
        {
            ReceiverMode.TleSimulation => "Simulated data is never authenticated",
            ReceiverMode.InternalPlusTle => "Device location: OSNMA needs an external receiver",
            _ => _livePosition is { IsSimulated: true } ? "Simulated data is never authenticated" : null
        };
        PositionTrust = PositionTrust.Evaluate(
            _liveOsnma.GetSummary(InavMessages.Any(m => m.Data.Length > 0)),
            AuthenticatedFix, _session.FirstFixUtc is not null, _lastAuthPvtReason, unavailable, DateTimeOffset.UtcNow);
        PositionTrustColors = PositionTrustColors.For(PositionTrust.Level);
        RefreshCockpit(summary: null, unavailable);
    }

    // =========================================================================
    // Cockpit: speed and signal ring, OSNMA start lights, tiles
    // =========================================================================

    private double? _speedMps;
    /// <summary>Ground speed from RMC, null without a valid fix.</summary>
    public double? SpeedMps { get => _speedMps; private set { if (SetProperty(ref _speedMps, value)) OnPropertyChanged(nameof(SpeedTileText)); } }

    private double? _courseDeg;
    public double? CourseDeg { get => _courseDeg; private set { if (SetProperty(ref _courseDeg, value)) OnPropertyChanged(nameof(TrackTileText)); } }

    public string SpeedTileText => SpeedMps is { } v ? FormattableString.Invariant($"{v * 3.6:F0}") : "---";
    public string TrackTileText => CourseDeg is { } c && SpeedMps is > 0.5 ? FormattableString.Invariant($"{c:000}°") : "---";

    private IReadOnlyList<int> _ringAuthenticatedSvids = Array.Empty<int>();
    /// <summary>Galileo satellites the ring paints green: empty unless the source can be authenticated.</summary>
    public IReadOnlyList<int> RingAuthenticatedSvids { get => _ringAuthenticatedSvids; private set => SetProperty(ref _ringAuthenticatedSvids, value); }

    private string _ringAltitudeText = "---";
    public string RingAltitudeText { get => _ringAltitudeText; private set => SetProperty(ref _ringAltitudeText, value); }

    private string _ringAccuracyText = "---";
    public string RingAccuracyText { get => _ringAccuracyText; private set => SetProperty(ref _ringAccuracyText, value); }

    private string _ringOsnmaLabel = "OSNMA STANDBY";
    public string RingOsnmaLabel { get => _ringOsnmaLabel; private set => SetProperty(ref _ringOsnmaLabel, value); }

    private IBrush _ringOsnmaBrush = LampItem.BrushFor(LightColor.Off);
    public IBrush RingOsnmaBrush { get => _ringOsnmaBrush; private set => SetProperty(ref _ringOsnmaBrush, value); }

    private IReadOnlyList<LampItem> _cockpitLamps = Array.Empty<LampItem>();
    public IReadOnlyList<LampItem> CockpitLamps { get => _cockpitLamps; private set => SetProperty(ref _cockpitLamps, value); }

    private string _cockpitOsnmaHint = string.Empty;
    public string CockpitOsnmaHint { get => _cockpitOsnmaHint; private set => SetProperty(ref _cockpitOsnmaHint, value); }

    private bool _isOsnmaStandby = true;
    /// <summary>The source can never be authenticated (device location, TLE): unlit lamps and a STANDBY badge.</summary>
    public bool IsOsnmaStandby { get => _isOsnmaStandby; private set => SetProperty(ref _isOsnmaStandby, value); }

    private void RefreshCockpit(OsnmaLiveSummary? summary, string? unavailable)
    {
        var now = DateTimeOffset.UtcNow;
        summary ??= _liveOsnma.GetSummary(InavMessages.Any(m => m.Data.Length > 0));
        bool canAuthenticate = unavailable is null;

        bool tleSky = SelectedMode != ReceiverMode.ExternalHardware;
        IsOsnmaStandby = tleSky;
        AuthenticationLights? lights = tleSky
            ? AuthenticationLights.Standby(SelectedMode == ReceiverMode.TleSimulation
                ? "The predicted sky carries no Galileo navigation messages, so nothing can be authenticated. Connect a receiver (USB, Bluetooth) or the UDP bridge to start the OSNMA checks."
                : "The device location carries no Galileo navigation messages, so nothing can be authenticated. Connect a receiver (USB, Bluetooth) or the UDP bridge to start the OSNMA checks.")
            : AuthenticationLights.Evaluate(summary, PositionTrust, AuthenticatedFix, _lastReceiverFixUtc, canAuthenticate, now);
        CockpitLamps = lights?.All.Select(l => new LampItem(l.Label, LampItem.BrushFor(l.Color))).ToList() ?? (IReadOnlyList<LampItem>)Array.Empty<LampItem>();
        CockpitOsnmaHint = lights?.Hint ?? (PositionTrust.Level == PositionTrustLevel.Alert
            ? $"{PositionTrust.Title}: {PositionTrust.Detail}"
            : PositionTrust.Detail);

        RingAuthenticatedSvids = canAuthenticate ? summary.UsableSvids : Array.Empty<int>();
        (RingOsnmaLabel, RingOsnmaBrush) =
            tleSky ? ("OSNMA STANDBY", LampItem.BrushFor(LightColor.Off)) :
            !canAuthenticate ? ("SIMULATED", LampItem.BrushFor(LightColor.Off)) :
            PositionTrust.Level switch
            {
                PositionTrustLevel.Authenticated => ("OSNMA AUTH FIX", LampItem.BrushFor(LightColor.Green)),
                PositionTrustLevel.Alert => ("OSNMA FAILED", LampItem.BrushFor(LightColor.Red)),
                _ => summary.UsableSvids.Count > 0
                    ? ($"OSNMA {summary.UsableSvids.Count} SAT AUTH", LampItem.BrushFor(LightColor.Orange))
                    : ("OSNMA WAITING", LampItem.BrushFor(LightColor.Off))
            };

        RingAltitudeText = EffectivePosition is { } p ? FormattableString.Invariant($"{p.AltitudeMeters:F0}") : "---";
        RingAccuracyText = !tleSky && _gstHorizontalErrorMeters is { } error ? FormattableString.Invariant($"{error:F1}") : "---";
    }

    /// <summary>Solves the Galileo-only position from OSNMA-authenticated ephemerides for one UBX-RXM-RAWX epoch.</summary>
    private void HandleRawxEpoch(RawxEpoch epoch, byte[] rawFrameOrPayload)
    {
        _session.Rawx(rawFrameOrPayload, epoch.ReceivedUtc);
        (double, double, double)? reference = _livePosition is { IsSimulated: false, EllipsoidalHeightMeters: { } h } p
            ? (p.Latitude, p.Longitude, h)
            : null;
        var ephemerides = _liveOsnma.GetAuthenticatedEphemerides();
        var fix = _pvtSolver.Solve(epoch, ephemerides, reference, out var reason);
        AuthenticatedFix = fix;
        if (fix is null)
        {
            _lastAuthPvtReason = reason;
            _session.NoFix(reason, ephemerides.Count, epoch.ReceivedUtc);
            AuthPvtLocationText = "--";
            AuthPvtDetailText = $"No authenticated fix: {reason}.";
        }
        else
        {
            _lastAuthPvtReason = null;
            var (firstFix, firstAdmissible) = _session.Fix(fix, epoch.ReceivedUtc);
            if (firstFix) AppendSystemLog("[AUTH-PVT] First fix from authenticated navigation data");
            if (firstAdmissible) AppendSystemLog("[AUTH-PVT] First OSNMA-authenticated Galileo position of the session");
            AuthPvtLocationText = FormattableString.Invariant($"{fix.LatitudeDeg:F6}°, {fix.LongitudeDeg:F6}°, h {fix.HeightM:F1} m");
            AuthPvtDetailText = FormattableString.Invariant(
                $"{string.Join(",", fix.UsedSvids.Select(s => $"E{s:D2}"))} · {fix.ModeLabel} · PDOP {fix.Pdop:F1} · RMS {fix.ResidualRmsM:F1} m · {fix.ConsistencyLabel}. OSNMA authenticates the navigation data; the ranges are receiver measurements.");
        }
        RefreshPositionTrust();
    }

    private void RefreshThreats()
    {
        var flags = new ThreatSimulationFlags(SimJamming, SimSpoofing, SimMeaconing, SimMacTamper);
        var gstStatus = _gstClock.GetStatus();
        var liveSummary = _liveOsnma.GetSummary(InavMessages.Any(m => m.Data.Length > 0));
        var bwStats = new BitwiseSessionStats(
            _bitwiseTotalChecked,
            _bitwiseMatched,
            _bitwiseMismatched,
            _bitwiseNoRef,
            _lastBitwiseResult);

        GstClockBanner = gstStatus.Summary;
        LiveOsnmaBanner = liveSummary.DetailText;
        RefreshPositionTrust();
        BitwiseStatsBanner = bwStats.TotalChecked == 0
            ? (IsAssistClientConnected
                ? $"Bitwise Cross-Check armed ({AssistClientUrl}) · awaiting 40-bit OSNMA frames"
                : "Bitwise Cross-Check: Standby (connect Assisted OSNMA client)")
            : $"Bitwise 40-bit OSNMA: {bwStats.MatchedCount} matched · {bwStats.MismatchCount} mismatch · {bwStats.NoReferenceCount} no-ref";

        ThreatAssessment = WithRfVerdict(_threatAnalyzer.Evaluate(
            DisplayedSatellites,
            InavMessages,
            GstRmsError,
            DgpsStationId,
            DgpsAge,
            flags,
            liveSummary,
            gstStatus,
            bwStats,
            _skySource));
        _session.OsnmaStatus(ThreatAssessment.OsnmaStatusText, ThreatAssessment.OsnmaDetails);
    }

    private void UpdateActiveSourceHeader()
    {
        var parts = new List<string>();
        if (IsSerialConnected) parts.Add($"TTY: {_serialService.ConnectedPortName}");
        if (IsBleConnected) parts.Add($"BLE: {_bleService.ConnectedDeviceName}");
        if (IsTcpConnected) parts.Add($"TCP: {_tcpService.RemoteEndpoint}");
        if (IsUdpListening) parts.Add($"UDP :{UdpPort}");
        if (IsTestStreamRunning) parts.Add("Simulated Test Stream");

        ActiveSourceHeader = parts.Count == 0
            ? "No active hardware transport · Configure /dev/tty*, BlueZ BLE, or UDP in Settings"
            : "Active Transports: " + string.Join("  |  ", parts);
    }

    // =========================================================================
    // Command Handlers
    // =========================================================================

    private async Task CopyCoordinatesAsync()
    {
        if (EffectivePosition is null) return;
        var text = FormattableString.Invariant($"{EffectivePosition.Latitude:F6}, {EffectivePosition.Longitude:F6}");
        if (_desktopHost is not null)
            await _desktopHost.SetClipboardTextAsync(text);
        CopyStatusText = "COPIED!";
        _ = Task.Delay(2000).ContinueWith(_ => RunOnUi(() => CopyStatusText = "DISPLAYED POSITION"));
    }

    private void OpenInBrowserMaps()
    {
        if (EffectivePosition is null) return;
        var url = FormattableString.Invariant(
            $"https://www.openstreetmap.org/?mlat={EffectivePosition.Latitude:F6}&mlon={EffectivePosition.Longitude:F6}#map=15/{EffectivePosition.Latitude:F6}/{EffectivePosition.Longitude:F6}");
        OpenUrl(url);
    }

    private async Task DownloadTlesAsync()
    {
        TleStatusText = "Downloading fresh TLE orbits from CelesTrak...";
        AppendSystemLog("[TLE] Fetching Galileo, GPS, GLONASS & BeiDou orbits from celestrak.org...");
        var snap = await _tleService.FetchAllOrbitsAsync();
        RunOnUi(() =>
        {
            if (snap is not null)
            {
                ApplyTleSnapshot(snap);
                AppendSystemLog($"[TLE] Loaded {snap.Elements.Count} satellites from CelesTrak.");
                RefreshAllTelemetryViews();
            }
            else
            {
                TleStatusText = "Download failed · Check internet connection";
                AppendSystemLog("[TLE] CelesTrak download failed.");
            }
        });
    }

    private void ApplyTleSnapshot(TleCacheSnapshot snapshot)
    {
        _cachedTles = snapshot.Elements;
        int gal = _cachedTles.Count(t => t.Constellation == "GALILEO");
        int gps = _cachedTles.Count(t => t.Constellation == "GPS");
        int glo = _cachedTles.Count(t => t.Constellation == "GLONASS");
        int bds = _cachedTles.Count(t => t.Constellation == "BEIDOU");

        TleStatusText = $"TLE: {snapshot.Describe(DateTimeOffset.UtcNow)}";
        TleLastDownloadText = snapshot.DownloadedAtUtc.ToLocalTime().ToString("yyyy-MM-dd HH:mm", CultureInfo.InvariantCulture);
        TleCountsSummary = $"Galileo: {gal} | GPS: {gps} | GLONASS: {glo} | BeiDou: {bds}";
    }

    private void RunAnnexASelfTest()
    {
        AnnexASelfTestResult = _osnmaEngine.RunAnnexASelfTest();
        AppendSystemLog($"[OSNMA] {AnnexASelfTestResult.Summary}");
    }

    private async Task SyncGstClockAsync()
    {
        GstClockBanner = "Synchronizing independent GST via SNTP / HTTPS...";
        var status = await _gstClock.SyncWithNetworkAsync();
        RunOnUi(() =>
        {
            GstClockBanner = status.Summary;
            AppendSystemLog($"[GST] {status.Summary}");
            RefreshThreats();
        });
    }

    private async Task LoadEuspaXmlKeysAsync()
    {
        if (string.IsNullOrWhiteSpace(MerkleTreeXmlPath) && string.IsNullOrWhiteSpace(PublicKeyXmlPath))
        {
            var pk = await PickFileAsync("Select OSNMA Public Key XML", ["*.xml", "*"]);
            if (pk is not null) PublicKeyXmlPath = pk;
        }

        if (string.IsNullOrWhiteSpace(MerkleTreeXmlPath) && string.IsNullOrWhiteSpace(PublicKeyXmlPath))
        {
            AppendSystemLog("[OSNMA] Select a MerkleTree.xml and/or PublicKey.xml file first.");
            return;
        }

        try
        {
            var mat = _liveOsnma.LoadEuspaXmlKeys(
                string.IsNullOrWhiteSpace(MerkleTreeXmlPath) ? null : MerkleTreeXmlPath,
                string.IsNullOrWhiteSpace(PublicKeyXmlPath) ? null : PublicKeyXmlPath);
            _assistStore.UpdateAssistMaterial(mat);
            AppendSystemLog($"[OSNMA] Loaded the public key files (PKID={mat.PublicKeyId?.ToString() ?? "--"}, MerkleRoot={(mat.MerkleRootHex is not null ? mat.MerkleRootHex[..12] + "..." : "--")}).");
            RefreshThreats();
        }
        catch (Exception ex)
        {
            AppendSystemLog($"[OSNMA] Failed to load the key files: {ex.Message}");
        }
    }

    private void ToggleAssistServer()
    {
        if (!AssistedOsnmaFeature.Enabled) return;
        if (_assistServer.IsRunning)
        {
            _assistServer.Stop();
            return;
        }

        try
        {
            _assistServer.Start(AssistServerPort);
        }
        catch (Exception ex)
        {
            AppendSystemLog($"[Assisted OSNMA] Could not start server on :{AssistServerPort}: {ex.Message}");
        }
    }

    private async Task ToggleAssistClientAsync()
    {
        if (!AssistedOsnmaFeature.Enabled) return;
        if (IsAssistClientConnected)
        {
            IsAssistClientConnected = false;
            AssistClientStatusText = "Disconnected";
            AppendSystemLog("[Assisted OSNMA] Client disconnected.");
            RefreshThreats();
            return;
        }

        var url = AssistClientUrl.Trim();
        if (string.IsNullOrWhiteSpace(url))
        {
            AppendSystemLog("[Assisted OSNMA] Enter a valid server URL (e.g. http://127.0.0.1:8095).");
            return;
        }

        AssistClientStatusText = $"Connecting to {url}...";
        try
        {
            var remoteGst = await _assistClient.FetchGstAsync(url);
            if (remoteGst is not null && DateTimeOffset.TryParse(remoteGst.UtcIso, CultureInfo.InvariantCulture, DateTimeStyles.RoundtripKind, out var netUtc))
                _gstClock.ApplyExternalNetworkUtc(netUtc, $"Assisted OSNMA ({url})");

            var assistMat = await _assistClient.FetchAssistMaterialAsync(url);
            string bootstrapNote = "no bootstrap material";
            if (assistMat is not null)
            {
                bool krootActivated = _liveOsnma.ApplyAssistMaterial(assistMat, isAssistedSource: true);
                bootstrapNote = krootActivated
                    ? "DSM-KROOT verified against local Public Key"
                    : $"bootstrap rejected: {_liveOsnma.LastAssistRejectionReason}";
            }

            RunOnUi(() =>
            {
                IsAssistClientConnected = true;
                AssistClientStatusText = $"Connected ({url})";
                AppendSystemLog($"[Assisted OSNMA] Connected to {url} (GST synced, 2s Bitwise cross-check enabled; {bootstrapNote}).");
                RefreshThreats();
            });
        }
        catch (Exception ex)
        {
            RunOnUi(() =>
            {
                IsAssistClientConnected = false;
                AssistClientStatusText = "Connection failed";
                AppendSystemLog($"[Assisted OSNMA] Client connect failed: {ex.Message}");
                RefreshThreats();
            });
        }
    }

    private void ResetBitwiseStats()
    {
        _bitwiseTotalChecked = 0;
        _bitwiseMatched = 0;
        _bitwiseMismatched = 0;
        _bitwiseNoRef = 0;
        _lastBitwiseResult = null;
    }

    private void ResetThreatSimulation()
    {
        SimJamming = false;
        SimSpoofing = false;
        SimMeaconing = false;
        SimMacTamper = false;
    }

    private void RefreshSerialPorts()
    {
        var prev = SelectedSerialPort?.PortName;
        AvailableSerialPorts.Clear();
        foreach (var p in LinuxSerialService.ScanPorts())
            AvailableSerialPorts.Add(p);

        SelectedSerialPort = prev is not null
            ? AvailableSerialPorts.FirstOrDefault(p => p.PortName == prev) ?? AvailableSerialPorts.FirstOrDefault()
            : AvailableSerialPorts.FirstOrDefault();

        AppendSystemLog($"[TTY] Discovered {AvailableSerialPorts.Count} Linux serial port(s).");
    }

    private void ToggleSerialConnection()
    {
        if (IsSerialConnected)
        {
            _serialService.Disconnect();
            return;
        }
        if (SelectedSerialPort is null)
        {
            AppendSystemLog("[TTY] No serial port selected. Plug in USB receiver and click Refresh.");
            return;
        }

        _serialService.RelayToUdp9090 = RelaySerialToUdp;
        _serialService.Connect(SelectedSerialPort.PortName, SelectedBaudRate, AutoInitZedF9p);
    }

    private async Task ToggleBleScanAsync()
    {
        if (IsBleScanning)
        {
            await _bleService.StopScanAsync();
            RunOnUi(() => IsBleScanning = false);
        }
        else
        {
            await _bleService.StartScanAsync();
            RunOnUi(() => IsBleScanning = _bleService.IsScanning);
        }
    }

    private async Task ConnectSelectedBleAsync()
    {
        if (SelectedBleDevice is null)
        {
            AppendSystemLog("[BLE] Select a discovered BlueZ BLE device first.");
            return;
        }
        IsBleScanning = false;
        await _bleService.ConnectAsync(SelectedBleDevice);
    }

    private void ToggleUdp()
    {
        if (IsUdpListening)
            _udpService.Stop();
        else
            _udpService.Start(UdpPort);
    }

    private async Task ToggleTcpAsync()
    {
        if (IsTcpConnected)
            _tcpService.Disconnect();
        else
            await _tcpService.ConnectAsync(TcpHost, TcpPort);
    }

    private void ToggleTestStream()
    {
        if (IsTestStreamRunning)
        {
            _testGenerator.Stop();
            IsTestStreamRunning = false;
        }
        else
        {
            SelectedMode = ReceiverMode.ExternalHardware;
            _testGenerator.Start();
            IsTestStreamRunning = true;
        }
        ForgetReceivedSatellites(); // simulated and received satellites are never mixed
        UpdateActiveSourceHeader();
        RefreshAllTelemetryViews();
    }

    private void ToggleSdrProcess()
    {
        if (IsSdrRunning)
        {
            _sdrProcess.Stop();
            return;
        }

        SdrConsoleLines.Clear();
        _sdrProcess.StartTrisatSdr(
            repoRoot: RepoRootPath,
            pythonExecutable: PythonExecutable,
            band1: SdrBand1,
            band2: SdrBand2,
            singleSdr: SdrSingleMode,
            udpPort: 5005,
            tcpPort: TcpPort,
            webPort: SdrWebPort,
            emitLegacySimulation: SdrEmitLegacySimulation);
    }

    private void ToggleSbfReplay()
    {
        if (IsSbfReplayRunning)
        {
            _sbfProcess.Stop();
            return;
        }

        _sbfProcess.StartSbfReplay(
            repoRoot: RepoRootPath,
            sbfFilePath: SbfFilePath,
            port: SbfReplayPort,
            merkleTreeXmlPath: string.IsNullOrWhiteSpace(MerkleTreeXmlPath) ? null : MerkleTreeXmlPath,
            publicKeyXmlPath: string.IsNullOrWhiteSpace(PublicKeyXmlPath) ? null : PublicKeyXmlPath,
            osnmaLibPath: string.IsNullOrWhiteSpace(OsnmaLibPath) ? null : OsnmaLibPath,
            pythonExecutable: PythonExecutable);
    }

    private async Task BrowseRepoRootAsync()
    {
        if (_desktopHost is null) return;
        var folder = await _desktopHost.PickFolderAsync("Select TRISAT Repository Root Folder");
        if (!string.IsNullOrWhiteSpace(folder))
            RepoRootPath = folder;
    }

    private async Task<string?> PickFileAsync(string title, string[] patterns)
    {
        if (_desktopHost is null) return null;
        return await _desktopHost.PickOpenFileAsync(title, patterns);
    }

    private async Task ExportNmeaLogAsync()
    {
        if (_desktopHost is null) return;
        var path = await _desktopHost.PickSaveFileAsync(
            "Export NMEA Telemetry Log",
            $"trisat_capture_{DateTime.Now:yyyyMMdd_HHmmss}.nmea",
            ["*.nmea", "*.log", "*.txt"]);

        if (!string.IsNullOrWhiteSpace(path))
        {
            await File.WriteAllLinesAsync(path, NmeaLines);
            AppendSystemLog($"[LOG] Exported {NmeaLines.Count} lines to {path}");
        }
    }

    private static void OpenUrl(string url)
    {
        try
        {
            if (OperatingSystem.IsLinux())
            {
                Process.Start(new ProcessStartInfo
                {
                    FileName = "xdg-open",
                    Arguments = url,
                    UseShellExecute = false
                });
            }
            else
            {
                Process.Start(new ProcessStartInfo { FileName = url, UseShellExecute = true });
            }
        }
        catch
        {
            // Ignore shell open errors
        }
    }

    // =========================================================================
    // Ring-Buffered UI Logs
    // =========================================================================

    private void AppendNmeaLine(string line)
    {
        _session.Rx(line); // the session log keeps everything, even while the terminal view is paused
        if (PauseNmeaLog) return;
        NmeaLines.Add(line);
        while (NmeaLines.Count > 200)
            NmeaLines.RemoveAt(0);
        ExportNmeaCommand.RaiseCanExecuteChanged();
    }

    private void AddInavMessage(GalileoINavMessage msg)
    {
        InavMessages.Insert(0, msg);
        while (InavMessages.Count > 150)
            InavMessages.RemoveAt(InavMessages.Count - 1);

        _session.Inav(msg);

        if (msg.IsSimulated)
            return;

        // OSNMA is broadcast on Galileo E1-B only; keep E5b / E6 pages in the log without feeding OSNMA.
        if (!string.Equals(msg.Band, "GAL_E1", StringComparison.OrdinalIgnoreCase))
            return;

        ParsedGalileoINavPage? parsed = null;
        if (msg.Data.Length >= 32)
            parsed = GalileoINavParser.TryParseUbxSfrbxPayload(msg.Svid, msg.Data);
        else if (msg.Data.Length == 30)
            parsed = GalileoINavParser.TryParseFull240BitPage(msg.Svid, msg.Data);

        // Same as Windows (audit F37): the verifier places each page in GST from in-band time words and the arrival
        // time; the network clock is only a fallback for display before the first time word.
        GstTime? pageGst = parsed is not null ? _liveOsnma.IngestPage(parsed, nowUtcOverride: msg.Timestamp) : null;
        _session.OsnmaEvents(_liveOsnma.DrainEvents());
        GstTime epochGst = pageGst
            ?? (msg.GstWeek.HasValue && msg.GstTow.HasValue
                ? new GstTime(msg.GstWeek.Value, msg.GstTow.Value)
                : _gstClock.GetCurrentNetworkGst());

        string? osnma40Hex = parsed is { CrcValid: true, HasNonZeroOsnma: true }
            ? parsed.Osnma40Hex
            : (msg.HasOsnmaField ? msg.OsnmaHkrootHex + msg.OsnmaMackHex : null);

        if (!string.IsNullOrEmpty(osnma40Hex) && osnma40Hex.Length == 10)
        {
            if (_assistServer.IsRunning)
                _assistStore.RecordReferencePage(msg.Svid, epochGst, osnma40Hex);

            if (IsAssistClientConnected)
            {
                var targetUrl = AssistClientUrl;
                var svid = msg.Svid;
                var gstSec = epochGst.TotalSeconds;
                _ = Task.Run(async () =>
                {
                    try
                    {
                        var bw = await _assistClient.CheckBitwiseAsync(targetUrl, svid, gstSec, osnma40Hex).ConfigureAwait(false);
                        if (bw is null) return;
                        _liveOsnma.RecordBitwiseResult(bw);
                        RunOnUi(() =>
                        {
                            _bitwiseTotalChecked++;
                            if (!bw.HasReference) _bitwiseNoRef++;
                            else if (bw.Matched) _bitwiseMatched++;
                            else
                            {
                                _bitwiseMismatched++;
                                AppendSystemLog($"[OSNMA BITWISE ALERT] {bw.Reason}");
                            }
                            _lastBitwiseResult = bw;
                            RefreshThreats();
                        });
                    }
                    catch
                    {
                        // Non-fatal network poll miss
                    }
                });
            }
        }
    }

    private void AppendSystemLog(string line)
    {
        _session.Sys(line);
        var stamped = $"[{DateTime.Now:HH:mm:ss}] {line}";
        SystemLogs.Insert(0, stamped);
        while (SystemLogs.Count > 150)
            SystemLogs.RemoveAt(SystemLogs.Count - 1);
    }

    private void AppendSdrConsole(string line)
    {
        SdrConsoleLines.Add(line);
        while (SdrConsoleLines.Count > 300)
            SdrConsoleLines.RemoveAt(0);
    }

    private void RunOnUi(Action action)
    {
        if (!_useUiDispatcher || Dispatcher.UIThread.CheckAccess())
            action();
        else
            Dispatcher.UIThread.Post(action);
    }

    public void Dispose()
    {
        _positionTrustTimer?.Stop();
        _assistServer.Dispose();
        _assistClient.Dispose();
        _testGenerator.Dispose();
        _udpService.Dispose();
        _tcpService.Dispose();
        _serialService.Dispose();
        _bleService.Dispose();
        _locationService.Dispose();
        _sdrProcess.Dispose();
        _sbfProcess.Dispose();
        _rfMonitor.Dispose();
        _session.Dispose();
    }
}
