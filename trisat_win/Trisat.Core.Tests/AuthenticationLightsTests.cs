using System;
using System.Linq;
using Trisat.Core.Models;
using Trisat.Core.Parsers;
using Xunit;

namespace Trisat.Core.Tests;

public class AuthenticationLightsTests
{
    private static readonly DateTimeOffset T0 = new(2026, 12, 20, 12, 0, 0, TimeSpan.Zero);

    private static OsnmaSatelliteStatus Sat(int svid, double ageSeconds) =>
        new(svid, true, 0, 0, 0, 0, null, null, null, T0.AddSeconds(-ageSeconds));

    private static OsnmaLiveSummary Summary(bool kroot, int[] authenticated, params OsnmaSatelliteStatus[] sats) => new(
        OsnmaReceptionStatus.Authenticated, null, HasTrustedPublicKey: true, HasVerifiedKroot: kroot, IsAssistedBootstrap: false,
        null, null, 0, 0, 0, 0, sats.Length, authenticated, sats, "");

    private static readonly PositionTrust NotAuthenticated = new(PositionTrustLevel.NotAuthenticated, "POSITION NOT AUTHENTICATED", "x");

    [Fact]
    public void NoSignal_AllRed()
    {
        var lights = AuthenticationLights.Evaluate(Summary(false, []), NotAuthenticated, null, null, true, T0)!;
        Assert.All(lights.All, l => Assert.Equal(LightColor.Red, l.Color));
        Assert.StartsWith("No Galileo OSNMA signal", lights.Hint);
    }

    [Fact]
    public void StaleOsnmaPages_DoNotCountAsSignal()
    {
        var lights = AuthenticationLights.Evaluate(Summary(false, [], Sat(5, 31)), NotAuthenticated, null, null, true, T0)!;
        Assert.Equal(LightColor.Red, lights.Key.Color);
        Assert.Equal(LightColor.Red, lights.Satellites[0].Color);
    }

    [Fact]
    public void AuthenticatedSatellitesComeFirst_ThenReceiving()
    {
        var summary = Summary(true, [12], Sat(5, 1), Sat(12, 1));
        var lights = AuthenticationLights.Evaluate(summary, NotAuthenticated, null, T0, true, T0)!;
        Assert.Equal(LightColor.Green, lights.Key.Color);
        Assert.Equal(("E12", LightColor.Green), (lights.Satellites[0].Label, lights.Satellites[0].Color));
        Assert.Equal(("E05", LightColor.Orange), (lights.Satellites[1].Label, lights.Satellites[1].Color));
        Assert.Equal(LightColor.Red, lights.Satellites[2].Color);
        Assert.Equal(LightColor.Blue, lights.Position.Color);
    }

    [Fact]
    public void SimulatedSource_HasNoLights()
    {
        Assert.Null(AuthenticationLights.Evaluate(Summary(true, [12], Sat(12, 1)), NotAuthenticated, null, T0, false, T0));
    }

    [Fact]
    public void Standby_IsSixUnlitLamps()
    {
        var lights = AuthenticationLights.Standby("predicted sky");
        Assert.Equal(6, lights.All.Count);
        Assert.All(lights.All, l => Assert.Equal(LightColor.Off, l.Color));
    }

    [Fact]
    public void Rmc_GivesSpeedInMetresPerSecondAndCourse()
    {
        var rmc = NmeaParser.TryParseRmc("$GNRMC,120000.00,A,4024.0000,N,00342.0000,W,10.0,87.5,201226,,,A*00")!;
        Assert.True(rmc.IsValid);
        Assert.Equal(5.14444, rmc.SpeedMps!.Value, 4);
        Assert.Equal(87.5, rmc.CourseDeg);
        var invalid = NmeaParser.TryParseRmc("$GNRMC,120000.00,V,,,,,,,201226,,,N*00")!;
        Assert.False(invalid.IsValid);
        Assert.Null(invalid.SpeedMps);
    }
}
