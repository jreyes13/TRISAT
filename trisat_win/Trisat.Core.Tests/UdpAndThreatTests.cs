using System.Net;
using System.Net.Sockets;
using System.Text;
using Trisat.Core.Engines;
using Trisat.Core.Models;
using Trisat.Core.Parsers;
using Trisat.Core.Services;
using Xunit;

namespace Trisat.Core.Tests;

public sealed class UdpAndThreatTests
{
    [Fact]
    public async Task UdpTelemetryService_ReceivesAsciiAndRawBinaryLoopbackPackets()
    {
        int testPort = 19091;
        using var svc = new UdpTelemetryService();

        var asciiTcs = new TaskCompletionSource<string>(TaskCreationOptions.RunContinuationsAsynchronously);
        var rawTcs = new TaskCompletionSource<byte[]>(TaskCreationOptions.RunContinuationsAsynchronously);

        svc.LineReceived += (line, _) => asciiTcs.TrySetResult(line);
        svc.RawBinaryReceived += (bytes, _) => rawTcs.TrySetResult(bytes);

        svc.Start(testPort);
        Assert.True(svc.IsListening);

        using var sender = new UdpClient();
        var ep = new IPEndPoint(IPAddress.Loopback, testPort);

        var nmeaBytes = Encoding.UTF8.GetBytes("$GNGGA,120000.00,4138.2680,N,00352.1340,W,1,09,0.9,837.0,M,48.0,M,,*63\n");
        await sender.SendAsync(nmeaBytes, ep);

        var rawBytes = new byte[] { (byte)'R', (byte)'A', (byte)'W', (byte)':', 0xB5, 0x62, 0x02, 0x13 };
        await sender.SendAsync(rawBytes, ep);

        var receivedLine = await asciiTcs.Task.WaitAsync(TimeSpan.FromSeconds(3));
        var receivedRaw = await rawTcs.Task.WaitAsync(TimeSpan.FromSeconds(3));

        Assert.StartsWith("$GNGGA,", receivedLine);
        Assert.Equal([0xB5, 0x62, 0x02, 0x13], receivedRaw);
        Assert.True(svc.PacketsReceived >= 2);
    }

    [Fact]
    public async Task UdpTelemetryService_RegistersWithTheBridgeAndIgnoresOtherClientsPings()
    {
        // Audit F23: the ESP32 stops broadcasting once a client registers, so every TRISAT app registers itself
        using var bridge = new UdpClient(new IPEndPoint(IPAddress.Loopback, 0));
        var bridgePort = ((IPEndPoint)bridge.Client.LocalEndPoint!).Port;
        int listenPort = 19093;
        using var svc = new UdpTelemetryService
        {
            RegistrationTarget = new IPEndPoint(IPAddress.Loopback, bridgePort),
            RegistrationInterval = TimeSpan.FromMilliseconds(100),
            IsOnBridgeNetwork = () => true,
        };
        var lines = new List<string>();
        svc.LineReceived += (line, _) => { lock (lines) lines.Add(line); };

        svc.Start(listenPort);
        // Not listening on the bridge's port: no ping, since the bridge would answer a port nobody reads
        await Task.Delay(300);
        Assert.Equal(0, svc.RegistrationPingsSent);
        svc.Stop();

        using var onBridgePort = new UdpTelemetryService
        {
            RegistrationTarget = new IPEndPoint(IPAddress.Loopback, listenPort + 1),
            RegistrationInterval = TimeSpan.FromMilliseconds(100),
            IsOnBridgeNetwork = () => true,
        };
        onBridgePort.LineReceived += (line, _) => { lock (lines) lines.Add(line); };
        onBridgePort.Start(listenPort + 1);
        using var other = new UdpClient();
        await other.SendAsync(Encoding.ASCII.GetBytes("TRISAT_PING\r\n"), new IPEndPoint(IPAddress.Loopback, listenPort + 1));
        var deadline = DateTime.UtcNow.AddSeconds(3);
        while ((onBridgePort.RegistrationPingsSent < 2 || onBridgePort.PingsIgnored < 1) && DateTime.UtcNow < deadline)
            await Task.Delay(20);
        Assert.True(onBridgePort.RegistrationPingsSent >= 2, $"pings {onBridgePort.RegistrationPingsSent}");
        Assert.True(onBridgePort.PingsIgnored >= 1);
        lock (lines) Assert.DoesNotContain(lines, l => l.Contains("TRISAT_PING"));

        // Off the bridge's network nothing is sent
        using var offNetwork = new UdpTelemetryService
        {
            RegistrationTarget = new IPEndPoint(IPAddress.Loopback, listenPort + 2),
            RegistrationInterval = TimeSpan.FromMilliseconds(50),
            IsOnBridgeNetwork = () => false,
        };
        offNetwork.Start(listenPort + 2);
        await Task.Delay(250);
        Assert.Equal(0, offNetwork.RegistrationPingsSent);
    }

    [Fact]
    public void SatelliteStore_RetainsWithinWindowAndPrunesExpired()
    {
        var store = new SatelliteStore(TimeSpan.FromSeconds(30));
        var t0 = DateTimeOffset.UtcNow;
        var sat1 = new SatelliteInfo("Galileo_2", 2, 60, 100, 44, GnssConstellation.Galileo, true, true);
        var sat2 = new SatelliteInfo("Gps_14", 14, 40, 210, 40, GnssConstellation.Gps, true, false);

        store.UpsertRange([sat1], t0);
        var mid = store.UpsertRange([sat2], t0.AddSeconds(20));
        Assert.Equal(2, mid.Count);

        var afterExpiry = store.GetActive(t0.AddSeconds(35));
        Assert.Single(afterExpiry);
        Assert.Equal(14, afterExpiry[0].Svid);
    }

    private static readonly SatelliteInfo[] HealthySky =
    [
        new("E02", 2, 60, 90, 45, GnssConstellation.Galileo, true, true),
        new("E11", 11, 50, 180, 43, GnssConstellation.Galileo, true, true)
    ];

    private static OsnmaLiveSummary Osnma(OsnmaReceptionStatus status) =>
        new OsnmaLiveVerifier().GetSummary(false) with { Status = status };

    private static GstClockStatus Clock(double drift, bool networkSynced = true) =>
        new GstClockService().GetStatus() with
        {
            DriftSeconds = drift,
            IsNetworkSynced = networkSynced,
            IsTimeSpoofingSuspected = Math.Abs(drift) > GstClockService.StrictSpoofingDriftThresholdSeconds
        };

    private static ThreatAssessment Assess(
        SatelliteInfo[]? sky = null, OsnmaLiveSummary? osnma = null, GstClockStatus? clock = null,
        ThreatSimulationFlags? simulation = null, SkySource source = SkySource.Received, string station = "N/A") =>
        new ThreatAnalyzer().Evaluate(sky ?? HealthySky, [], "N/A", station, "2.0s", simulation ?? new(), osnma, clock, null, source);

    [Fact]
    public void ThreatAnalyzer_MissingDataIsNotCheckedNeverGood()
    {
        var levelsOnly = Assess(station: "0123");
        Assert.Equal((ThreatTone.Clear, "NORMAL LEVELS"), (levelsOnly.JammingTone, levelsOnly.JammingStatusText));
        Assert.Equal((ThreatTone.NotChecked, "NOT CHECKED"), (levelsOnly.SpoofingTone, levelsOnly.SpoofingStatusText));
        Assert.Equal((ThreatTone.NotChecked, "NO ALERTS, NOT ALL CHECKED"), (levelsOnly.OverallTone, levelsOnly.OverallText));
        Assert.True(levelsOnly.IsDgpsActive);

        var nothing = Assess([]);
        Assert.Equal("NOT CHECKED", nothing.JammingStatusText);
        Assert.Equal((ThreatTone.NotChecked, "NOT CHECKED"), (nothing.OverallTone, nothing.OverallText));

        // Estimated levels of a predicted sky are no reception
        Assert.Equal(ThreatTone.NotChecked, Assess(source: SkySource.Predicted).JammingTone);

        var all = Assess(osnma: Osnma(OsnmaReceptionStatus.Authenticated), clock: Clock(0.3));
        Assert.Equal("NO SIGN FOUND", all.SpoofingStatusText);
        Assert.Equal((ThreatTone.Clear, "NO ALERTS"), (all.OverallTone, all.OverallText));
        Assert.Equal(ThreatTone.NotChecked, Assess(osnma: Osnma(OsnmaReceptionStatus.BitwiseVerified)).SpoofingTone);
    }

    [Fact]
    public void ThreatAnalyzer_RealFailureIsNeverHidden()
    {
        var every = new ThreatSimulationFlags(true, true, true, true);
        foreach (var source in Enum.GetValues<SkySource>())
        {
            var failed = Assess(osnma: Osnma(OsnmaReceptionStatus.TamperDetected), clock: Clock(0.3), simulation: every, source: source);
            Assert.Equal((ThreatTone.Alert, "OSNMA CHECK FAILED"), (failed.OverallTone, failed.OverallText));
            Assert.Equal("OSNMA TAMPER DETECTED", failed.OsnmaStatusText);
        }
    }

    [Fact]
    public void ThreatAnalyzer_ClockMismatchDependsOnTheReference()
    {
        var synced = Assess(clock: Clock(-30));
        Assert.Equal((ThreatTone.Alert, "TIME MISMATCH"), (synced.OverallTone, synced.OverallText));
        Assert.Contains("-30.0 s", synced.SpoofingDetails);
        // Against the clock of the computer alone, that clock may be the wrong one
        var unsynced = Assess(clock: Clock(30, networkSynced: false));
        Assert.Equal((ThreatTone.Caution, "CLOCK MISMATCH"), (unsynced.OverallTone, unsynced.OverallText));
    }

    [Fact]
    public void ThreatAnalyzer_WeakSignalsAndDrills()
    {
        var weak = Assess(HealthySky.Select(s => s with { Cno = 20 }).ToArray());
        Assert.Equal((ThreatTone.Caution, "WEAK SIGNALS"), (weak.OverallTone, weak.OverallText));

        foreach (var drill in new ThreatSimulationFlags[] { new(Jamming: true), new(Spoofing: true), new(Meaconing: true), new(MacTamper: true) })
        {
            var result = Assess(simulation: drill);
            Assert.Equal(ThreatTone.Simulated, result.OverallTone);
            Assert.Contains("SIMULATED", result.OverallText);
        }
        var stream = Assess(source: SkySource.Simulated);
        Assert.Equal((ThreatTone.Simulated, ThreatTone.Simulated), (stream.JammingTone, stream.SpoofingTone));
    }

    [Fact]
    public void Gst_ReadsTheRmsAndTheHorizontalError()
    {
        // RMS 12.0, ellipse 3.4 x 2.5, latitude 3.0, longitude 4.0, altitude 9.0
        var gst = NmeaParser.TryParseGst(NmeaParser.FormatSentence("GNGST,120000.00,12.0,3.4,2.5,14.2,3.0,4.0,9.0"));
        Assert.NotNull(gst);
        Assert.Equal("±12.00 m", gst.RmsError);
        Assert.Equal("Lat ±3.00m, Lon ±4.00m", gst.LatLonError);
        Assert.Equal(5.0, gst.HorizontalErrorMeters!.Value, 9);
        Assert.Null(NmeaParser.TryParseGst(NmeaParser.FormatSentence("GNGST,120000.00,,,,,,,"))!.HorizontalErrorMeters);
    }
}
