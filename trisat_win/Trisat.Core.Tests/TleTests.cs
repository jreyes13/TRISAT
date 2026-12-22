using System.Globalization;
using System.Net;
using Trisat.Core.Engines;
using Trisat.Core.Models;
using Xunit;

namespace Trisat.Core.Tests;

/// <summary>Predicted sky against testdata/tle, whose answers come from satellite.js, the library of the website.</summary>
public sealed class TleTests
{
    private static List<string[]> Rows(string name) =>
        File.ReadLines(Path.Combine(AppContext.BaseDirectory, "Fixtures", name)).Skip(1).Select(l => l.Split(',')).ToList();

    private static readonly List<(int? Number, TleData Tle)> Sets = Rows("tle_set.csv")
        .Select(f => (f[1].Length > 0 ? int.Parse(f[1], CultureInfo.InvariantCulture) : (int?)null, new TleData(f[2], f[0], f[3], f[4]))).ToList();

    private static readonly List<double[]> Cases = Rows("tle_cases.csv")
        .Select(f => f.Select(v => double.Parse(v, CultureInfo.InvariantCulture)).ToArray()).ToList();

    [Fact]
    public void PositionsAndAnglesMatchTheReference()
    {
        var orbits = Sets.ToDictionary(s => s.Tle.Orbit!.CatalogNumber, s => s.Tle.Orbit!);
        Assert.Equal(378, Cases.Count);
        foreach (var c in Cases)
        {
            var orbit = orbits[(int)c[0]];
            var utc = DateTimeOffset.FromUnixTimeMilliseconds((long)c[1]);
            var r = orbit.Position(utc)!.Value;
            Assert.InRange(r.X - c[5], -0.01, 0.01);
            Assert.InRange(r.Y - c[6], -0.01, 0.01);
            Assert.InRange(r.Z - c[7], -0.01, 0.01);
            var look = orbit.LookAngles(utc, c[2], c[3], c[4])!.Value;
            Assert.InRange(look.Elevation - c[9], -1e-4, 1e-4);
            Assert.InRange(Math.IEEERemainder(look.Azimuth - c[8], 360) * Math.Cos(c[9] * Math.PI / 180), -1e-4, 1e-4);
        }
    }

    [Fact]
    public void NumbersAreTheOnesReceiversUse()
    {
        Assert.All(Sets, s => Assert.Equal(s.Number, s.Tle.Number));
        Assert.Null(GnssSatelliteNumbers.Number("GSAT0999 (GALILEO 99)", "GALILEO"));
    }

    [Fact]
    public void DamagedOrForeignElementSetsAreRefused()
    {
        var tle = Sets[0].Tle;
        Assert.NotNull(Sgp4DeepSpace.Parse(tle.Line1, tle.Line2));
        Assert.Null(Sgp4DeepSpace.Parse(tle.Line1, tle.Line2.Replace("56.9", "57.9")));
        Assert.Null(Sgp4DeepSpace.Parse(tle.Line1, Sets[1].Tle.Line2));
        Assert.Null(Sgp4DeepSpace.Parse("", ""));
        // The International Space Station: a near-Earth orbit, outside this model
        Assert.Null(Sgp4DeepSpace.Parse("1 25544U 98067A   08264.51782528 -.00002182  00000-0 -11606-4 0  2927",
            "2 25544  51.6416 247.4627 0006703 130.5360 325.0288 15.72125391563537"));
    }

    /// <summary>The whole sky for one place and time, and nothing at all without element sets.</summary>
    [Fact]
    public void SkyplotShowsEverySatelliteAboveTheMask()
    {
        var numbered = Sets.Where(s => s.Number is not null).Select(s => s.Tle.Orbit!.CatalogNumber).ToHashSet();
        var expected = Cases.Where(c => c[2] == -35 && c[9] >= 10 && numbered.Contains((int)c[0])).ToList();
        var utc = DateTimeOffset.FromUnixTimeMilliseconds((long)expected[0][1]);
        var sky = OrbitPropagator.PropagateToSkyplot(Sets.Select(s => s.Tle).ToList(), 0, -35, -60, referenceUtc: utc);
        Assert.Equal(expected.Count, sky.Count);
        Assert.True(sky.Count > 24);
        Assert.DoesNotContain(sky, s => s.IsGalileo && s.UsedInFix && GnssSatelliteNumbers.GalileoOutOfService.Contains(s.Svid));
        // The slider moves the time, nothing else
        Assert.Equal(sky, OrbitPropagator.PropagateToSkyplot(Sets.Select(s => s.Tle).ToList(), 6, -35, -60, referenceUtc: utc.AddHours(-6)));
        Assert.Empty(OrbitPropagator.PropagateToSkyplot([], 0, -35, -60));
    }

    /// <summary>A failed download keeps the previous orbits, and a cache written by an older version still loads.</summary>
    [Fact]
    public async Task DownloadsAreCachedAndAFailureKeepsThePreviousOrbits()
    {
        var path = Path.Combine(Path.GetTempPath(), $"trisat-tle-{Guid.NewGuid():N}.json");
        try
        {
            var answers = new Answers();
            var service = new TleService(new HttpClient(answers), path);
            Assert.Null(service.LoadCached());
            Assert.Equal(126, (await service.FetchAllOrbitsAsync())!.Elements.Count);
            answers.Failing = "GROUP=beidou";
            Assert.Equal(126, (await service.FetchAllOrbitsAsync())!.Elements.Count);
            answers.Failing = "celestrak";
            Assert.Null(await service.FetchAllOrbitsAsync());
            Assert.Equal(126, service.LoadCached()!.Elements.Count);

            var tle = Sets[0].Tle;
            File.WriteAllText(path, $$"""
                {"DownloadedAtUtc":"2026-12-22T00:00:00+00:00","Elements":[{"Name":"{{tle.Name}}","Svid":"37846","Constellation":"GALILEO",
                "Line1":"{{tle.Line1}}","Line2":"{{tle.Line2}}","InclinationDegrees":56.9,"MeanAnomalyDegrees":31.1}]}
                """);
            var old = service.LoadCached()!;
            Assert.Equal(11, old.Elements.Single().Number);
            Assert.Equal("1 satellites, orbits 20 days old: refresh them", old.Describe(old.Epoch!.Value.AddDays(20.5)));
        }
        finally
        {
            File.Delete(path);
        }
    }

    private sealed class Answers : HttpMessageHandler
    {
        public string Failing { get; set; } = "none";

        protected override Task<HttpResponseMessage> SendAsync(HttpRequestMessage request, CancellationToken ct)
        {
            var url = request.RequestUri!.ToString();
            if (url.Contains(Failing, StringComparison.Ordinal))
                return Task.FromResult(new HttpResponseMessage(HttpStatusCode.Forbidden));
            var name = url.Contains("galileo") ? "GALILEO" : url.Contains("gps") ? "GPS" : url.Contains("glo") ? "GLONASS" : "BEIDOU";
            var text = string.Join("\r\n", Sets.Where(s => s.Tle.Constellation == name).Select(s => $"{s.Tle.Name}  \r\n{s.Tle.Line1}\r\n{s.Tle.Line2}"));
            return Task.FromResult(new HttpResponseMessage(HttpStatusCode.OK) { Content = new StringContent(text) });
        }
    }
}
