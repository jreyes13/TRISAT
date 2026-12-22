using System.Buffers.Binary;
using System.Globalization;
using System.Net.Sockets;
using Trisat.Core.Models;

namespace Trisat.Core.Rf;

/// <summary>rtl_tcp connection settings. Gain is in tenths of a dB (rtl_tcp convention).</summary>
public sealed record RfMonitorSettings(
    string Host = "127.0.0.1",
    int Port = 1234,
    long CenterHz = 1_575_420_000,
    long SampleRate = 2_048_000,
    int GainTenthsDb = 400,
    bool BiasTee = false,
    int Ppm = 0);

/// <summary>Immutable view of the monitor, raised on a background thread.</summary>
public sealed record RfMonitorSnapshot(
    bool IsConnected,
    string StatusText,
    string TunerName,
    RfLevel Level,
    string LevelDetail,
    double? PowerDb,
    double? RiseDb,
    double? NarrowbandExcessDb,
    double? ClippingPercent,
    float[] SpectrumDb,
    double SamplesPerSecond)
{
    public static RfMonitorSnapshot Disconnected(string status = "RTL-SDR not connected.") =>
        new(false, status, "", RfLevel.Off, "", null, null, null, null, Array.Empty<float>(), 0);
}

/// <summary>
/// RF interference monitor for the Galileo E1 / GPS L1 band with an RTL-SDR, through an rtl_tcp server
/// (<c>rtl_tcp -a 127.0.0.1</c> on the same PC, or any rtl_tcp on the LAN). It tunes 1575.42 MHz with a fixed
/// gain (AGC off, so power changes are visible) and reports, once per second, wideband power rise,
/// narrowband peaks and ADC clipping against a learned baseline. It does not decode Galileo and never feeds
/// the position or the OSNMA status: it is an independent RF watchdog.
/// </summary>
public sealed class RtlTcpInterferenceMonitor : IDisposable
{
    private static readonly Dictionary<uint, string> Tuners = new()
    {
        [1] = "E4000", [2] = "FC0012", [3] = "FC0013", [4] = "FC2580", [5] = "R820T/R820T2", [6] = "R828D"
    };

    private readonly object _gate = new();
    private readonly RfInterferenceClassifier _classifier = new();
    private CancellationTokenSource? _cts;
    private RfMonitorSnapshot _snapshot = RfMonitorSnapshot.Disconnected();

    /// <summary>Raised on a background thread whenever the state changes (at most once per second while streaming).</summary>
    public event Action<RfMonitorSnapshot>? SnapshotChanged;

    /// <summary>Session-log lines (<c>[RF] ...</c>), raised on a background thread.</summary>
    public event Action<string>? LogMessage;

    public RfMonitorSnapshot Snapshot { get { lock (_gate) return _snapshot; } }

    public bool IsConnected => Snapshot.IsConnected;

    public void Connect(RfMonitorSettings settings)
    {
        Disconnect(quiet: true);
        var cts = new CancellationTokenSource();
        lock (_gate)
        {
            _cts = cts;
            _classifier.Reset();
        }
        Publish(RfMonitorSnapshot.Disconnected($"Connecting to rtl_tcp at {settings.Host}:{settings.Port}…"));
        _ = Task.Run(() => RunAsync(settings, cts.Token));
    }

    public void Disconnect(bool quiet = false)
    {
        CancellationTokenSource? cts;
        bool wasConnected;
        lock (_gate)
        {
            cts = _cts;
            _cts = null;
            wasConnected = _snapshot.IsConnected;
        }
        if (cts is null) return;
        cts.Cancel();
        if (wasConnected && !quiet) LogMessage?.Invoke("[RF] RTL-SDR disconnected by the user");
        Publish(quiet ? _snapshot with { IsConnected = false, Level = RfLevel.Off } : RfMonitorSnapshot.Disconnected());
    }

    /// <summary>Forgets the baseline and learns it again (only while the band is known to be clean).</summary>
    public void ResetBaseline()
    {
        lock (_gate) _classifier.Reset();
        var s = Snapshot;
        Publish(s with { RiseDb = null, NarrowbandExcessDb = null, Level = s.IsConnected ? RfLevel.Learning : s.Level });
    }

    public void Dispose() => Disconnect(quiet: true);

    private bool IsCurrent(CancellationToken token)
    {
        lock (_gate) return _cts is not null && _cts.Token == token && !token.IsCancellationRequested;
    }

    private void Publish(RfMonitorSnapshot snapshot)
    {
        lock (_gate) _snapshot = snapshot;
        SnapshotChanged?.Invoke(snapshot);
    }

    private async Task RunAsync(RfMonitorSettings settings, CancellationToken token)
    {
        bool connected = false;
        try
        {
            using var client = new TcpClient { ReceiveBufferSize = 512 * 1024 };
            using (var connectTimeout = CancellationTokenSource.CreateLinkedTokenSource(token))
            {
                connectTimeout.CancelAfter(TimeSpan.FromSeconds(5));
                await client.ConnectAsync(settings.Host, settings.Port, connectTimeout.Token).ConfigureAwait(false);
            }
            using var stream = client.GetStream();
            await stream.WriteAsync(Configuration(settings), token).ConfigureAwait(false);

            var header = new byte[12];
            await stream.ReadExactlyAsync(header, token).ConfigureAwait(false);
            uint? tunerType = ParseHeader(header);
            string tuner = tunerType is uint t ? Tuners.GetValueOrDefault(t, $"tuner type {t}") : "";
            if (!IsCurrent(token)) return;
            connected = true;
            Publish(RfMonitorSnapshot.Disconnected() with
            {
                IsConnected = true,
                Level = RfLevel.Learning,
                TunerName = tuner,
                StatusText = tunerType is null
                    ? "Connected, but the server did not send an rtl_tcp header."
                    : $"Streaming 1575.42 MHz from the RTL-SDR ({tuner})."
            });
            LogMessage?.Invoke(string.Create(CultureInfo.InvariantCulture,
                $"[RF] RTL-SDR connected via rtl_tcp {settings.Host}:{settings.Port}, {settings.CenterHz / 1e6:F2} MHz, gain {settings.GainTenthsDb / 10.0:F1} dB, AGC off"));

            var analyzer = new RfSpectrumAnalyzer();
            var buffer = new byte[256 * 1024];
            while (!token.IsCancellationRequested)
            {
                int n = await stream.ReadAsync(buffer, token).ConfigureAwait(false);
                if (n == 0) throw new EndOfStreamException("rtl_tcp server closed the stream.");
                if (analyzer.Process(buffer.AsSpan(0, n)) is { } m) Apply(m, token);
            }
        }
        catch (OperationCanceledException) when (token.IsCancellationRequested)
        {
            // Disconnected by the user
        }
        catch (Exception ex)
        {
            if (!IsCurrent(token)) return;
            string text = !connected
                ? $"rtl_tcp connection failed: {ex.Message}. Is rtl_tcp running (rtl_tcp -a 127.0.0.1)?"
                : ex is EndOfStreamException ? ex.Message : $"rtl_tcp stream ended: {ex.Message}";
            Publish(RfMonitorSnapshot.Disconnected(text));
            if (connected) LogMessage?.Invoke($"[RF] RTL-SDR disconnected: {text}");
            lock (_gate) if (_cts?.Token == token) _cts = null;
        }
    }

    private void Apply(RfMeasurement m, CancellationToken token)
    {
        RfClassification c;
        lock (_gate) c = _classifier.Classify(m);
        if (!IsCurrent(token)) return;
        if (c.LogLine is not null) LogMessage?.Invoke(c.LogLine);
        Publish(Snapshot with
        {
            Level = c.Level,
            LevelDetail = c.Detail,
            PowerDb = m.PowerDb,
            RiseDb = c.RiseDb,
            NarrowbandExcessDb = c.NarrowbandExcessDb,
            ClippingPercent = m.ClippingPercent,
            SpectrumDb = m.SpectrumDb,
            SamplesPerSecond = m.SamplesPerSecond
        });
    }

    /// <summary>rtl_tcp command: 1-byte opcode + 4-byte big-endian parameter.</summary>
    public static byte[] Command(byte op, uint value)
    {
        var b = new byte[5];
        b[0] = op;
        BinaryPrimitives.WriteUInt32BigEndian(b.AsSpan(1), value);
        return b;
    }

    public static byte[] Configuration(RfMonitorSettings s) =>
    [
        .. Command(0x02, (uint)s.SampleRate),        // sample rate
        .. Command(0x01, (uint)s.CenterHz),          // centre frequency
        .. Command(0x05, unchecked((uint)s.Ppm)),     // frequency correction (ppm)
        .. Command(0x08, 0),                         // RTL2832 digital AGC off
        .. Command(0x03, 1),                         // tuner gain mode: manual
        .. Command(0x04, (uint)s.GainTenthsDb),      // tuner gain (tenths of dB)
        .. Command(0x0E, s.BiasTee ? 1u : 0u),        // bias tee (active antenna power)
    ];

    /// <summary>Parses the 12-byte rtl_tcp header ("RTL0", tuner type, gain count); null if it is not one.</summary>
    public static uint? ParseHeader(ReadOnlySpan<byte> h) =>
        h.Length >= 12 && h[0] == (byte)'R' && h[1] == (byte)'T' && h[2] == (byte)'L' && h[3] == (byte)'0'
            ? BinaryPrimitives.ReadUInt32BigEndian(h.Slice(4, 4))
            : null;
}

/// <summary>Adds the RTL-SDR verdict to the jamming card of a threat assessment.</summary>
public static class RfThreatOverlay
{
    public static ThreatAssessment Apply(ThreatAssessment assessment, RfMonitorSnapshot? rf)
    {
        if (rf is null || !rf.IsConnected || rf.Level is RfLevel.Off or RfLevel.Learning) return assessment;
        // Numbers only when the band is not clean, so a clean verdict never carries stale figures.
        string line = rf.Level == RfLevel.Clean
            ? " RTL-SDR monitor: CLEAN."
            : $" RTL-SDR monitor: {rf.Level.Label()} ({rf.LevelDetail}).";
        if (rf.Level == RfLevel.Interference)
        {
            return assessment with
            {
                JammingTone = ThreatTone.Alert,
                JammingStatusText = "RF INTERFERENCE (RTL-SDR)",
                JammingDetails = assessment.JammingDetails + line
            };
        }
        if (rf.Level == RfLevel.Elevated && assessment.JammingTone is (ThreatTone.Clear or ThreatTone.NotChecked))
        {
            return assessment with
            {
                JammingTone = ThreatTone.Caution,
                JammingStatusText = "ELEVATED NOISE (RTL-SDR)",
                JammingDetails = assessment.JammingDetails + line
            };
        }
        return assessment with { JammingDetails = assessment.JammingDetails + line };
    }
}
