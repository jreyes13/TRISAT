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
                recorder.ResetDeduplication();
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
}
