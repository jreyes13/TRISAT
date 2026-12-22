using System;
using System.Collections.Concurrent;
using System.Linq;
using System.Net;
using System.Net.Sockets;
using System.Threading;
using System.Threading.Tasks;
using Trisat.Core.Models;
using Trisat.Core.Rf;
using Xunit;

namespace Trisat.Core.Tests;

public class RfMonitorTests
{
    /// <summary>Interleaved unsigned 8-bit I/Q: noise plus an optional complex tone (cycles per sample).</summary>
    private static byte[] Iq(int samples, double noise, double tone = 0, double toneFreq = 0.1, int seed = 1)
    {
        var rnd = new Random(seed);
        var output = new byte[samples * 2];
        for (int n = 0; n < samples; n++)
        {
            double nI = (rnd.NextDouble() + rnd.NextDouble() + rnd.NextDouble() - 1.5) * noise;
            double nQ = (rnd.NextDouble() + rnd.NextDouble() + rnd.NextDouble() - 1.5) * noise;
            double i = nI + tone * Math.Cos(2 * Math.PI * toneFreq * n);
            double q = nQ + tone * Math.Sin(2 * Math.PI * toneFreq * n);
            output[2 * n] = (byte)Math.Clamp((int)Math.Round(127.5 + i * 127.5), 0, 255);
            output[2 * n + 1] = (byte)Math.Clamp((int)Math.Round(127.5 + q * 127.5), 0, 255);
        }
        return output;
    }

    private static RfMeasurement Measure(byte[] data, int chunk = int.MaxValue)
    {
        var now = DateTimeOffset.UnixEpoch;
        var analyzer = new RfSpectrumAnalyzer(() => now);
        for (int offset = 0; offset < data.Length; offset += chunk)
            analyzer.Process(data.AsSpan(offset, Math.Min(chunk, data.Length - offset)));
        now = now.AddSeconds(1);
        return analyzer.Process(ReadOnlySpan<byte>.Empty) ?? throw new InvalidOperationException("no measurement");
    }

    [Fact]
    public void Fft_PutsAToneInItsBin()
    {
        const int n = 64;
        var re = Enumerable.Range(0, n).Select(k => Math.Cos(2 * Math.PI * 5 * k / n)).ToArray();
        var im = Enumerable.Range(0, n).Select(k => Math.Sin(2 * Math.PI * 5 * k / n)).ToArray();
        RfSpectrumAnalyzer.Fft(re, im);
        var mags = Enumerable.Range(0, n).Select(k => re[k] * re[k] + im[k] * im[k]).ToArray();
        Assert.Equal(5, Array.IndexOf(mags, mags.Max()));
        Assert.Equal(n, Math.Sqrt(mags[5]), 9);
    }

    [Fact]
    public void NarrowbandTone_RaisesPeakToMedian()
    {
        // 16 kB reads like the socket stream, so about 50 spectra are averaged per second.
        var clean = Measure(Iq(400_000, 0.2), 16_384);
        var jammed = Measure(Iq(400_000, 0.2, tone: 0.3), 16_384);
        Assert.True(clean.PeakToMedianDb < 6.0, $"clean {clean.PeakToMedianDb}");
        Assert.True(jammed.PeakToMedianDb - clean.PeakToMedianDb > 12.0, $"jammed {jammed.PeakToMedianDb}");
        Assert.True(jammed.PowerDb > clean.PowerDb);
        Assert.Equal(128, jammed.SpectrumDb.Length);
    }

    [Fact]
    public void OddChunks_GiveTheSamePower()
    {
        var data = Iq(100_000, 0.3);
        Assert.Equal(Measure(data).PowerDb, Measure(data, 4097).PowerDb, 9);
    }

    [Fact]
    public void Clipping_CountsSaturatedBytes()
    {
        var data = Enumerable.Range(0, 40_000).Select(i => (byte)(i % 100 == 0 ? 0 : i % 100 == 1 ? 255 : 127)).ToArray();
        Assert.Equal(2.0, Measure(data).ClippingPercent, 9);
    }

    private static RfMeasurement M(double power, double peak = 3.0, double clip = 0) => new(power, peak, clip, Array.Empty<float>(), 2.048e6);

    [Fact]
    public void Classifier_LearnsThenRatesAndLogsOnlyChanges()
    {
        var c = new RfInterferenceClassifier(baselineSeconds: 5);
        for (int i = 0; i < 4; i++) Assert.Equal(RfLevel.Learning, c.Classify(M(-20)).Level);
        var learned = c.Classify(M(-20));
        Assert.StartsWith("[RF] Baseline learned", learned.LogLine);
        Assert.Equal(-20, c.BaselineDb!.Value, 9);

        var clean = c.Classify(M(-19));
        Assert.Equal(RfLevel.Clean, clean.Level);
        Assert.NotNull(clean.LogLine);
        Assert.Null(c.Classify(M(-19.5)).LogLine);
        Assert.Equal(RfLevel.Elevated, c.Classify(M(-16)).Level);
        var alert = c.Classify(M(-13));
        Assert.Equal(RfLevel.Interference, alert.Level);
        Assert.StartsWith("[RF] Interference alert", alert.LogLine);
        Assert.Equal(RfLevel.Interference, c.Classify(M(-20, peak: 15.5)).Level);
        Assert.Equal(RfLevel.Elevated, c.Classify(M(-20, clip: 0.6)).Level);
    }

    [Fact]
    public void RtlTcp_CommandsAndHeader()
    {
        var cfg = RtlTcpInterferenceMonitor.Configuration(new RfMonitorSettings(BiasTee: true));
        Assert.Equal(35, cfg.Length);
        Assert.Equal(new byte[] { 0x02, 0x00, 0x1F, 0x40, 0x00 }, cfg[0..5]);   // 2 048 000
        Assert.Equal(new byte[] { 0x01, 0x5D, 0xE7, 0x00, 0x60 }, cfg[5..10]);  // 1 575 420 000
        Assert.Equal(new byte[] { 0x04, 0, 0, 0x01, 0x90 }, cfg[25..30]);       // 40.0 dB
        Assert.Equal(new byte[] { 0x0E, 0, 0, 0, 1 }, cfg[30..35]);
        Assert.Equal(5u, RtlTcpInterferenceMonitor.ParseHeader("RTL0"u8.ToArray().Concat(new byte[] { 0, 0, 0, 5, 0, 0, 0, 29 }).ToArray()));
        Assert.Null(RtlTcpInterferenceMonitor.ParseHeader(new byte[12]));
    }

    private static ThreatAssessment Assessment(ThreatTone jamming = ThreatTone.Clear) => new(
        OsnmaReceptionStatus.NotAvailable, ThreatTone.NotChecked, "", "", jamming, "NORMAL LEVELS", "Mean C/N0 of 40 dB-Hz.",
        ThreatTone.NotChecked, "NOT CHECKED", "", false, "", "");

    [Fact]
    public void Overlay_RaisesJammingOnlyOnInterference()
    {
        var rf = RfMonitorSnapshot.Disconnected() with { IsConnected = true, Level = RfLevel.Interference, LevelDetail = "Wideband +7.0 dB" };
        var raised = RfThreatOverlay.Apply(Assessment(), rf);
        Assert.Equal(ThreatTone.Alert, raised.OverallTone);
        Assert.Equal(ThreatTone.Alert, RfThreatOverlay.Apply(Assessment(ThreatTone.Simulated), rf).OverallTone);
        Assert.Equal("RF INTERFERENCE (RTL-SDR)", raised.JammingStatusText);
        Assert.Contains("RTL-SDR monitor: INTERFERENCE", raised.JammingDetails);

        var elevated = RfThreatOverlay.Apply(Assessment(), rf with { Level = RfLevel.Elevated });
        Assert.Equal(ThreatTone.Caution, elevated.JammingTone);
        Assert.Contains("ELEVATED", elevated.JammingDetails);

        var plain = Assessment();
        Assert.Same(plain, RfThreatOverlay.Apply(plain, rf with { Level = RfLevel.Learning }));
    }

    /// <summary>End to end against a fake rtl_tcp server on localhost: header, configuration, streaming, log lines.</summary>
    [Fact]
    public async Task Monitor_ConnectsToAFakeRtlTcpServer()
    {
        var listener = new TcpListener(IPAddress.Loopback, 0);
        listener.Start();
        int port = ((IPEndPoint)listener.LocalEndpoint).Port;
        var received = new byte[35];
        var server = Task.Run(async () =>
        {
            using var client = await listener.AcceptTcpClientAsync();
            using var s = client.GetStream();
            await s.WriteAsync("RTL0"u8.ToArray().Concat(new byte[] { 0, 0, 0, 5, 0, 0, 0, 29 }).ToArray());
            await s.ReadExactlyAsync(received);
            var block = Iq(65_536, 0.2);
            var until = DateTime.UtcNow.AddSeconds(2.6);
            try
            {
                while (DateTime.UtcNow < until)
                {
                    await s.WriteAsync(block);
                    await Task.Delay(20);
                }
            }
            catch (Exception) { /* client went away */ }
        });

        var logs = new ConcurrentQueue<string>();
        using var monitor = new RtlTcpInterferenceMonitor();
        monitor.LogMessage += logs.Enqueue;
        var settings = new RfMonitorSettings(Port: port);
        monitor.Connect(settings);
        var deadline = DateTime.UtcNow.AddSeconds(5);
        while (DateTime.UtcNow < deadline && monitor.Snapshot.SpectrumDb.Length == 0) await Task.Delay(50);
        var state = monitor.Snapshot;
        monitor.Disconnect();
        await server.WaitAsync(TimeSpan.FromSeconds(5));
        listener.Stop();

        Assert.True(state.IsConnected);
        Assert.Equal("R820T/R820T2", state.TunerName);
        Assert.Equal(RfLevel.Learning, state.Level);
        Assert.Equal(128, state.SpectrumDb.Length);
        Assert.Equal(RtlTcpInterferenceMonitor.Configuration(settings), received);
        Assert.Contains(logs, l => l.StartsWith($"[RF] RTL-SDR connected via rtl_tcp 127.0.0.1:{port}"));
        Assert.Contains("[RF] RTL-SDR disconnected by the user", logs);
        Assert.False(monitor.IsConnected);
    }
}
