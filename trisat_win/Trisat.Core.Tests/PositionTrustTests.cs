using System;
using Trisat.Core.Models;
using Xunit;

namespace Trisat.Core.Tests;

public class PositionTrustTests
{
    private static readonly DateTimeOffset T0 = new(2026, 12, 15, 15, 17, 0, TimeSpan.Zero);

    private static OsnmaLiveSummary Summary(int failedTags = 0) => new(
        OsnmaReceptionStatus.Authenticated, null, HasTrustedPublicKey: true, HasVerifiedKroot: true, IsAssistedBootstrap: false,
        null, null, 10, 5, 20, failedTags, 6, new[] { 5, 12, 16, 25 }, Array.Empty<OsnmaSatelliteStatus>(), "");

    private static AuthenticatedPositionFix Fix(double pdop = 3.2, PvtConsistency consistency = PvtConsistency.Passed) => new(
        T0, new GstTime(1425, 228210), 0, 0, 0, 0, new[] { 5, 12, 16, 25 }, AuthenticatedPvtMode.DualFrequencyIonoFree,
        pdop, 1, 1, 1, 4.7, 1, Array.Empty<int>(), consistency);

    private static PositionTrust Evaluate(AuthenticatedPositionFix? fix, double ageSeconds = 0, int failedTags = 0, string? unavailable = null) =>
        PositionTrust.Evaluate(Summary(failedTags), fix, hadFix: fix is not null, null, unavailable, T0.AddSeconds(ageSeconds));

    [Fact]
    public void AuthenticatedSatellitesAlone_AreNotAnAuthenticatedPosition()
    {
        var trust = Evaluate(null);
        Assert.Equal(PositionTrustLevel.NotAuthenticated, trust.Level);
        Assert.StartsWith("4 satellites authenticated, no position", trust.Detail);
    }

    [Fact]
    public void OnlyARecentFix_IsAuthenticated()
    {
        Assert.Equal(PositionTrustLevel.Authenticated, Evaluate(Fix(), 10).Level);
        Assert.Equal("POSITION AUTHENTICATION LOST", Evaluate(Fix(), 10.1).Title);
        Assert.Equal(PositionTrustLevel.NotAuthenticated, Evaluate(Fix(), unavailable: "Simulated").Level);
    }

    [Fact]
    public void FailedChecks_AreNeverGreen()
    {
        Assert.Equal(PositionTrustLevel.Caution, Evaluate(Fix(consistency: PvtConsistency.Failed)).Level);
        Assert.Equal(PositionTrustLevel.Caution, Evaluate(Fix(pdop: 20)).Level);
        Assert.Equal(PositionTrustLevel.Alert, Evaluate(Fix(), failedTags: 1).Level);
    }

    [Fact]
    public void FourSatellites_StayGreenButSayTheRangesWereNotCrossChecked()
    {
        var noCheck = Evaluate(Fix(consistency: PvtConsistency.NotTestable));
        Assert.Equal(PositionTrustLevel.Authenticated, noCheck.Level);
        Assert.StartsWith("No redundancy check (4 satellites) · ", noCheck.Detail);
        Assert.StartsWith("Ranges cross-checked · ", Evaluate(Fix()).Detail);
    }

    [Fact]
    public void AnAmbiguousExclusion_IsAmber()
    {
        var trust = Evaluate(Fix(consistency: PvtConsistency.Ambiguous) with { FaultExcludedSvids = new[] { 12 }, AlternativeSeparationM = 224.8 });
        Assert.Equal(PositionTrustLevel.Caution, trust.Level);
        Assert.Equal("OSNMA-AUTHENTICATED POSITION · AMBIGUOUS", trust.Title);
        Assert.StartsWith("Another set of satellites also fits, 225 m away · ", trust.Detail);
    }
}
