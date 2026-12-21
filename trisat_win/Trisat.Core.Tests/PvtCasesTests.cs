using System;
using System.Collections.Generic;
using System.Globalization;
using System.IO;
using System.Linq;
using Trisat.Core.Engines;
using Trisat.Core.Models;
using Trisat.Core.Services;
using Xunit;

namespace Trisat.Core.Tests;

/// <summary>
/// The shared cases of testdata/pvt/pvt_cases.csv, whose answers were calculated apart from the engines. The Android
/// and iOS suites run the same file, so the same measurements get the same PDOP and the same decision everywhere
/// (audit F05: the 192 pushed ranges; F08: one PDOP definition; F10: both sides of 10 and 20).
/// </summary>
public class PvtCasesTests
{
    private sealed record Case(string Name, double[] Receiver, bool Dual, int[] Used, double Pdop, string State, string Level,
        double ErrorM, RawxEpoch Epoch);

    private static double D(string s) => double.Parse(s, CultureInfo.InvariantCulture);

    private static List<Case> Cases() => File.ReadLines(Path.Combine(AppContext.BaseDirectory, "Fixtures", "pvt_cases.csv"))
        .Where(l => l.Length > 0 && l[0] != '#').Skip(1).Select(line =>
        {
            var f = line.Split(',');
            bool dual = f[6] == "dual";
            var ranges = f[7].Split('+').Select(m => m.Split(':')).SelectMany(m => (dual ? new[] { 0, 5 } : new[] { 0 })
                .Select(sig => new RawxMeasurement(2, int.Parse(m[0]), sig, D(m[1]), 0, 0, 40, 0.5, true))).ToList();
            return new Case(f[0], Geodesy.LlhToEcef(D(f[1]), D(f[2]), D(f[3])), dual, f[8].Split('+').Select(int.Parse).ToArray(),
                D(f[9]), f[10], f[11], D(f[12]),
                new RawxEpoch(D(f[4]), int.Parse(f[5]), 18, true, ranges, DateTimeOffset.UnixEpoch));
        }).ToList();

    [Fact]
    public void SharedCases_GetTheIndependentAnswer()
    {
        var ephemerides = OsnmaLiveCaptureTests.SlowMacEphemerides();
        var solver = new GalileoPvtSolver();
        var cases = Cases();
        int greenFarOff = 0;
        foreach (var c in cases)
        {
            var fix = solver.Solve(c.Epoch, ephemerides, null, out var reason);
            if (c.Level == "none")
            {
                Assert.True(fix is null, $"{c.Name}: PDOP {fix?.Pdop}");
                Assert.Contains("PDOP above 20", reason);
                continue;
            }
            Assert.True(fix is not null, $"{c.Name}: {reason}");
            Assert.Equal(c.Used, fix!.UsedSvids);
            Assert.True(Math.Abs(c.Pdop - fix.Pdop) < 0.002, $"{c.Name}: PDOP {fix.Pdop}, expected {c.Pdop}");
            Assert.Equal(c.Dual, fix.Mode == AuthenticatedPvtMode.DualFrequencyIonoFree);
            string state = fix.Consistency switch
            {
                PvtConsistency.NotTestable => "unchecked",
                PvtConsistency.Passed => "passed",
                PvtConsistency.Failed => "failed",
                _ => "ambiguous",
            };
            Assert.True(c.State == state, $"{c.Name}: {state}, expected {c.State}");
            Assert.True(c.Level == "green" == PositionTrust.IsAdmissible(fix), c.Name);
            var p = Geodesy.LlhToEcef(fix.LatitudeDeg, fix.LongitudeDeg, fix.HeightM);
            double error = Math.Sqrt(p.Zip(c.Receiver, (a, b) => (a - b) * (a - b)).Sum());
            Assert.True(Math.Abs(error - c.ErrorM) < 0.05 + c.ErrorM * 1e-3, $"{c.Name}: error {error} m, expected {c.ErrorM} m");
            if (PositionTrust.IsAdmissible(fix) && error > 100)
            {
                greenFarOff++;
                // Never presented as cross-checked: the text says that such an error can go unnoticed
                Assert.Contains(PositionTrust.RedundancyText(fix), new[] { PositionTrust.NoRedundancy, PositionTrust.LimitedCheck });
            }
        }
        Assert.Equal(192, cases.Count(c => c.Name.StartsWith("push")));
        Assert.Equal(cases.Count(c => c.Level == "green" && c.ErrorM > 100), greenFarOff);
    }

    /// <summary>Audit F12: an amber epoch first and a green one later: two different "first" times, on screen and in the log.</summary>
    [Fact]
    public void AnAmberFix_IsNotTheFirstAuthenticatedPosition()
    {
        var ephemerides = OsnmaLiveCaptureTests.SlowMacEphemerides();
        var byName = Cases().ToDictionary(c => c.Name);
        AuthenticatedPositionFix Fix(string name) => new GalileoPvtSolver().Solve(byName[name].Epoch, ephemerides, null, out _)!;
        var dir = Path.Combine(Path.GetTempPath(), $"trisat-first-{Guid.NewGuid():N}");
        try
        {
            var t = new DateTimeOffset(2026, 12, 21, 10, 0, 0, TimeSpan.Zero);
            string path;
            using (var recorder = new DesktopSessionRecorder(new SessionLogWriter(dir, appLabel: "TRISAT Test")))
            {
                path = recorder.Writer.FilePath;
                Assert.Equal((true, false), recorder.Fix(Fix("limit10_above"), t));
                Assert.Null(recorder.FirstAdmissibleFixUtc);
                Assert.Equal((false, true), recorder.Fix(Fix("limit10_below"), t.AddSeconds(2)));
                Assert.Equal((false, false), recorder.Fix(Fix("control_e1"), t.AddSeconds(3)));
                Assert.Equal(t, recorder.FirstFixUtc);
                Assert.Equal(t.AddSeconds(2), recorder.FirstAdmissibleFixUtc);
                recorder.Reset();
                Assert.Equal((true, true), recorder.Fix(Fix("control_e1"), t.AddSeconds(9)));
            }
            var lines = File.ReadAllLines(path);
            Assert.StartsWith("2026-12-21T10:00:00.000Z", lines.First(l => l.Contains("FIRST fix from authenticated")));
            Assert.StartsWith("2026-12-21T10:00:02.000Z", lines.First(l => l.Contains("FIRST authenticated Galileo fix")));
        }
        finally
        {
            if (Directory.Exists(dir)) Directory.Delete(dir, recursive: true);
        }
    }
}
