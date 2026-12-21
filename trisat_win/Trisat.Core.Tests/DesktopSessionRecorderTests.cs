using System;
using System.IO;
using System.Linq;
using Trisat.Core.Models;
using Trisat.Core.Services;
using Xunit;

namespace Trisat.Core.Tests;

/// <summary>Audit F37: the session log lines both desktop apps write, in the shared format.</summary>
public sealed class DesktopSessionRecorderTests
{
    [Fact]
    public void WritesTheSharedLinesAndRepeatsNoStatusOrReason()
    {
        var dir = Path.Combine(Path.GetTempPath(), $"trisat-recorder-{Guid.NewGuid():N}");
        try
        {
            var at = new DateTimeOffset(2026, 12, 21, 10, 0, 0, TimeSpan.Zero);
            string path;
            using (var recorder = new DesktopSessionRecorder(new SessionLogWriter(dir, appLabel: "TRISAT Test")))
            {
                path = recorder.Writer.FilePath;
                Assert.StartsWith("[LOG] Session log: ", recorder.StartupLine);
                recorder.Rx("$GNGGA,1*00");
                recorder.Inav(new GalileoINavMessage(Guid.NewGuid(), 11, 2, new byte[] { 0xAB, 0x01 }, 0, at, CrcValid: true));
                recorder.Inav(new GalileoINavMessage(Guid.NewGuid(), 5, 4, new byte[] { 0x02 }, 0, at, IsSimulated: true));
                recorder.OsnmaStatus("NO DATA", "waiting");
                recorder.OsnmaStatus("NO DATA", "waiting");
                recorder.OsnmaStatus("VERIFIED", "3 tags");
                recorder.Rawx(new byte[] { 0xB5, 0x62, 0x02, 0x15 }, at);
                recorder.NoFix("fewer than 4 SVs", 2, at);
                recorder.NoFix("fewer than 4 SVs", 2, at);
                recorder.Reset();
                recorder.NoFix("fewer than 4 SVs", 2, at);
                recorder.Sys("hello");
            }

            var lines = File.ReadAllLines(path);
            Assert.Contains(lines, l => l.EndsWith("[RX] $GNGGA,1*00"));
            Assert.Contains(lines, l => l.EndsWith("[INAV] E11 GAL_E1 WT2 CRC OK AB01"));
            Assert.Contains(lines, l => l.EndsWith("[INAV-SIMULATED] E05 GAL_E1 WT4 CRC FAIL 02"));
            Assert.Single(lines, l => l.Contains("[OSNMA-STATUS] NO DATA"));
            Assert.Single(lines, l => l.Contains("[OSNMA-STATUS] VERIFIED · 3 tags"));
            Assert.Contains(lines, l => l.StartsWith("2026-12-21T10:00:00.000Z [RAWX] B5620215"));
            Assert.Equal(2, lines.Count(l => l.Contains("[AUTH-PVT] NO FIX · fewer than 4 SVs · authenticated ephemerides 2")));
            Assert.Contains(lines, l => l.EndsWith("[SYS] hello"));
        }
        finally
        {
            if (Directory.Exists(dir)) Directory.Delete(dir, recursive: true);
        }
    }

    /// <summary>
    /// Audit F18: the clock's source, offset and uncertainty go to the log with the data: at the start, when it is
    /// synchronised, once a minute, and at once when the clock is moved. The same text as on Android and iPad/Mac.
    /// </summary>
    [Fact]
    public void WritesWhatIsKnownAboutTheClock()
    {
        var dir = Path.Combine(Path.GetTempPath(), $"trisat-clock-{Guid.NewGuid():N}");
        try
        {
            var clock = new GstClockService();
            var now = (Wall: new DateTimeOffset(2026, 12, 21, 10, 0, 0, TimeSpan.Zero), Mono: 100.0);
            string path;
            using (var recorder = new DesktopSessionRecorder(new SessionLogWriter(dir, appLabel: "TRISAT Test"), clock, () => now))
            {
                path = recorder.Writer.FilePath;
                void Step(double wall, double mono)
                {
                    now = (now.Wall.AddSeconds(wall), now.Mono + mono);
                    recorder.Rawx(new byte[] { 0xB5, 0x62 }, now.Wall);
                }
                Step(0, 0);
                Step(59, 59);   // nothing new
                Step(1, 1);     // a minute
                clock.ApplyExternalNetworkUtc(DateTimeOffset.UtcNow.AddSeconds(2), "SNTP (time.example)", 0.02);
                Step(1, 1);     // synchronised
                Step(4, 1);     // moved by 3 s
                Step(1, 1);
            }
            var lines = File.ReadAllLines(path).Where(l => l.Contains("[CLOCK]")).Select(l => l[(l.IndexOf(']') + 2)..]).ToArray();
            Assert.Equal(4, lines.Length);
            Assert.Equal("source device clock · offset unknown · uncertainty unknown · monotonic 100.000 s · keys checked against the device clock", lines[0]);
            Assert.Contains("monotonic 160.000 s", lines[1]);
            Assert.StartsWith("source SNTP (time.example) · offset +", lines[2]);
            Assert.EndsWith("uncertainty 0.020 s · monotonic 161.000 s · keys checked against the network time", lines[2]);
            Assert.EndsWith(" · JUMP +3.000 s", lines[3]);
            Assert.Contains($"· session ", File.ReadLines(path).First());
            Assert.EndsWith(" · format 2", File.ReadLines(path).First());
        }
        finally
        {
            if (Directory.Exists(dir)) Directory.Delete(dir, recursive: true);
        }
    }

    /// <summary>
    /// Audit F31 with a real full disk. <c>TRISAT_FULL_DISK</c> names a folder on a small volume made for the test
    /// (testdata/README.md); without it the test only says so.
    /// </summary>
    [Fact]
    public void FullDisk_StopsTheLogVisiblyAndANewFileContinues()
    {
        if (Environment.GetEnvironmentVariable("TRISAT_FULL_DISK") is not { Length: > 0 } volume
            || new DriveInfo(volume).TotalSize >= 64L << 20)
        {
            Console.WriteLine("NOT RUN: TRISAT_FULL_DISK is not a small volume");
            return;
        }
        var log = new SessionLogWriter(Path.Combine(volume, "Desktop"));
        var line = new string('x', 1000);
        for (int i = 0; i < 100_000 && log.LastError is null; i++)
            log.Write("SYS", line);
        Assert.NotNull(log.LastError);
        Assert.False(log.IsActive);
        Assert.StartsWith("STOPPED at", log.StatusText);
        Assert.True(new FileInfo(log.FilePath).Length > 1 << 20);
        File.Delete(log.FilePath); // room again
        Assert.True(log.StartNewFile());
        log.Write("SYS", "after the disk had room again");
        log.Dispose();
        Assert.Contains("after the disk had room again", File.ReadAllText(log.FilePath));
        File.Delete(log.FilePath);
    }
}
