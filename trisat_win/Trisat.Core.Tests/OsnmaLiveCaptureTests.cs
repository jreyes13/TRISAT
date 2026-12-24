using System.Globalization;
using System.Security.Cryptography;
using Trisat.Core.Engines;
using Trisat.Core.Models;
using Trisat.Core.Parsers;
using Trisat.Core.Services;
using Xunit;
using Xunit.Abstractions;

namespace Trisat.Core.Tests;

/// <summary>
/// Replays a real ZED-F9P Galileo E1-B UBX-RXM-SFRBX capture (Fixtures/zedf9p_e1b_sfrbx_live.csv, 270 s, 6 SVs)
/// through the live OSNMA verifier. The capture's PC clock ran ~7.7 s ahead of GNSS time, which also exercises
/// the in-band page timing (pages must not be placed from the PC clock).
/// </summary>
public class OsnmaLiveCaptureTests(ITestOutputHelper output)
{
    private const double CapturePcClockAheadSeconds = 7.7;

    // Live DSM-KROOT (DSM_ID 1) as broadcast during the capture: NMA header 0x92 || DSM-KROOT bytes 1..28
    // (CIDKR=1, HF=0, MF=0, KS=128, TS=40, MACLT=34, WN_K=1424, TOWH_K=44, alpha, KROOT).
    private const string LiveKrootSignedMessageHex = "9250492205902CC5EFE33668F241617E7B88C62997A500ACB3A4D4A277";
    private const byte LiveDsmKrootByte0 = 0x22; // NB_DK=2 (8 blocks) | PKID=2

    [Fact]
    public void LiveCapture_WithoutPublicKey_TagsAreHmacConsistentButNeverAuthenticated()
    {
        var (verifier, lastArrival) = Replay(publicKeyAndDsm: null);

        var summary = verifier.GetSummary(hasAnyInavMessages: true, nowUtcOverride: lastArrival);
        Assert.True(summary.AssembledSubframes >= 15, $"assembled {summary.AssembledSubframes}");
        Assert.True(summary.ConsistentUnauthenticatedTags >= 20, $"consistent {summary.ConsistentUnauthenticatedTags}");
        Assert.Equal(0, summary.InconsistentUnauthenticatedTags);
        Assert.Equal(0, summary.VerifiedTags);
        Assert.Equal(0, summary.FailedTags);
        Assert.False(summary.HasVerifiedKroot);
        Assert.Equal(OsnmaReceptionStatus.Unverified, summary.Status);
        Assert.Empty(summary.AuthenticatedSvids);
        Assert.Contains("not authenticated", summary.DetailText);
    }

    [Fact]
    public void LiveCapture_WithSignedKroot_AuthenticatesTeslaKeysTagsAndSatellites()
    {
        var (verifier, lastArrival) = Replay(BuildTestSignedLiveDsmKroot());

        var summary = verifier.GetSummary(hasAnyInavMessages: true, nowUtcOverride: lastArrival);
        output.WriteLine(summary.DetailText);
        output.WriteLine($"keys={summary.VerifiedTeslaKeys} rejected={summary.RejectedTeslaKeys} tags={summary.VerifiedTags} failed={summary.FailedTags} inconclusive={summary.InconclusiveTags} subframes={summary.AssembledSubframes}");
        Assert.True(summary.HasVerifiedKroot);
        Assert.True(summary.VerifiedTeslaKeys >= 7, $"keys {summary.VerifiedTeslaKeys}");
        Assert.Equal(0, summary.RejectedTeslaKeys);
        Assert.True(summary.VerifiedTags >= 20, $"tags {summary.VerifiedTags}");
        Assert.Equal(0, summary.FailedTags);
        Assert.Equal(OsnmaReceptionStatus.Authenticated, summary.Status);
        Assert.Contains(3, summary.AuthenticatedSvids);
        Assert.Contains(5, summary.AuthenticatedSvids);
        Assert.Contains(13, summary.AuthenticatedSvids);

        // Authentication expires when no fresh tag arrives for 5 minutes
        var later = verifier.GetSummary(hasAnyInavMessages: true, nowUtcOverride: lastArrival.AddMinutes(10));
        Assert.Empty(later.AuthenticatedSvids);
        // ...but the authenticated ephemerides stay usable for the position, up to 4 h from toe
        Assert.Equal(verifier.GetAuthenticatedEphemerides().Keys.OrderBy(k => k), later.UsableSvids);
        Assert.NotEmpty(later.UsableSvids);
        Assert.Empty(verifier.GetSummary(hasAnyInavMessages: true, nowUtcOverride: lastArrival.AddHours(5)).UsableSvids);
    }

    [Fact]
    public void EuspaXml_RealFiles_PublicKeyIsVerifiedLeafOfMerkleTree()
    {
        var tree = EuspaOsnmaXmlLoader.LoadMerkleTreeFromFile(FixturePath(EuspaMerkleXml));
        var pk = EuspaOsnmaXmlLoader.LoadPublicKeyFromFile(FixturePath(EuspaPublicKeyXml));

        Assert.Equal("832E15EDE55655EAC6E399A539477B7C034CCE24C3C93FFC904ACD9BF842F04E", tree.RootHex);
        Assert.Equal(4, tree.RootLevel);
        Assert.Equal(2, pk.PublicKeyId);
        Assert.Equal(1, pk.MerkleLeafIndex);
        Assert.Equal("02219204B5CA6C46B623EEED6CDD2CDDB1F7D6A7532767E5B8DA0DE1EBD695FC99", pk.CompressedHex);
        Assert.True(EuspaOsnmaXmlLoader.VerifyPublicKeyInMerkleTree(tree, pk));
        Assert.Equal(pk.CompressedHex, tree.EmbeddedPublicKey?.CompressedHex);

        // A key that is not in the tree must be rejected when both files are loaded together
        var forged = pk with { CompressedHex = OsnmaEngine.AnnexANpkCompressed };
        Assert.False(EuspaOsnmaXmlLoader.VerifyPublicKeyInMerkleTree(tree, forged));
    }

    [Fact]
    public void LiveCapture_RealEuspaPublicKey_VerifiesBroadcastKrootAndAuthenticates()
    {
        var clock = new GstClockService();
        clock.ApplyExternalNetworkUtc(DateTimeOffset.UtcNow.AddSeconds(-CapturePcClockAheadSeconds), "test (capture PC offset)");
        var verifier = new OsnmaLiveVerifier(clock);
        var material = verifier.LoadEuspaXmlKeys(FixturePath(EuspaMerkleXml), FixturePath(EuspaPublicKeyXml));
        Assert.Equal(2, material.PublicKeyId);

        DateTimeOffset last = default;
        var events = new List<OsnmaLiveEvent>();
        foreach (var (arrival, page) in LoadCapture())
        {
            verifier.IngestPage(page, nowUtcOverride: arrival);
            events.AddRange(verifier.DrainEvents());
            last = arrival;
        }

        var summary = verifier.GetSummary(hasAnyInavMessages: true, nowUtcOverride: last);
        output.WriteLine(summary.DetailText);
        output.WriteLine($"kroot={summary.ActiveKrootHex} keys={summary.VerifiedTeslaKeys} tags={summary.VerifiedTags} failed={summary.FailedTags}");
        Assert.True(summary.HasVerifiedKroot, "broadcast DSM-KROOT signature must verify with the EUSPA PKID 2 key");
        Assert.False(summary.IsAssistedBootstrap);
        Assert.True(summary.VerifiedTags > 0);
        Assert.Equal(0, summary.FailedTags);
        Assert.Equal(OsnmaReceptionStatus.Authenticated, summary.Status);

        // The event stream (session log) matches the counters
        Assert.Single(events, e => e.Kind == OsnmaLiveEventKind.KrootVerified);
        Assert.Equal(summary.VerifiedTeslaKeys, events.Count(e => e.Kind == OsnmaLiveEventKind.TeslaKeyVerified));
        Assert.Equal(summary.VerifiedTags, events.Count(e => e.Kind == OsnmaLiveEventKind.TagAuthenticated));
        Assert.DoesNotContain(events, e => e.Kind is OsnmaLiveEventKind.TagFailed or OsnmaLiveEventKind.KrootRejected);
        Assert.Empty(verifier.DrainEvents());
        foreach (var e in events.Take(4))
            output.WriteLine($"{e.Kind}: {e.Message}");
    }

    [Fact]
    public void LiveCapture_RealEuspaKey_YieldsPlausibleAuthenticatedEphemerides()
    {
        var auth = ReplayWithRealKey().GetAuthenticatedEphemerides();
        output.WriteLine($"authenticated ephemerides: {string.Join(",", auth.Keys.OrderBy(k => k).Select(k => $"E{k:D2}"))}");
        Assert.True(auth.Count >= 4, "at least four authenticated ephemerides expected in the capture");

        foreach (var (svid, a) in auth)
        {
            var eph = a.Ephemeris;
            Assert.Equal(svid, eph.Svid);
            Assert.InRange(eph.SqrtA, 5430, 5450);                         // a ~ 29 600 km
            Assert.InRange(eph.Eccentricity, 0, 0.01);
            Assert.InRange(eph.I0 * 180 / Math.PI, 54, 58);                // Galileo inclination ~56 deg
            var pos = GalileoPvtSolver.SatellitePosition(eph, eph.Toe, out _);
            double r = Math.Sqrt(pos[0] * pos[0] + pos[1] * pos[1] + pos[2] * pos[2]);
            Assert.InRange(r, 29.3e6, 29.9e6);
            output.WriteLine($"E{svid:D2} IODnav {eph.IodNav} toe {eph.Toe} healthy {eph.IsHealthy} |r| {r / 1000:F1} km");
        }
    }

    [Fact]
    public void AuthenticatedPvt_SyntheticRangesFromCaptureEphemerides_RecoverKnownPosition()
    {
        var auth = ReplayWithRealKey().GetAuthenticatedEphemerides();
        var truth = (Lat: 50.110100, Lon: 14.446428, H: 262.4);
        var truthEcef = Geodesy.LlhToEcef(truth.Lat, truth.Lon, truth.H);
        double tRx = auth.Values.Max(a => a.Ephemeris.Toe) + 600;
        const double clockBiasM = 12_345.6;
        var meas = SyntheticMeasurements(auth, truth, tRx, clockBiasM, _ => 40);
        output.WriteLine($"visible authenticated satellites: {meas.Count / 2}");
        Assert.True(meas.Count / 2 >= 4, "need four visible satellites for the synthetic check");

        var epoch = new RawxEpoch(tRx, 1424 + 1024, 18, true, meas, DateTimeOffset.UtcNow);
        var fix = new GalileoPvtSolver().Solve(epoch, auth, receiverReference: null, out var reason);

        Assert.True(fix is not null, reason);
        var enu = Geodesy.EcefToEnu(truthEcef, Geodesy.LlhToEcef(fix!.LatitudeDeg, fix.LongitudeDeg, fix.HeightM),
            truth.Lat * Math.PI / 180, truth.Lon * Math.PI / 180);
        double err = Math.Sqrt(enu[0] * enu[0] + enu[1] * enu[1] + enu[2] * enu[2]);
        output.WriteLine($"fix {fix.LatitudeDeg:F6},{fix.LongitudeDeg:F6} h {fix.HeightM:F2} err {err:F3} m PDOP {fix.Pdop:F1} sats {string.Join(",", fix.UsedSvids)}");
        Assert.True(err < 0.05, $"position error {err:F3} m");
        Assert.Equal(AuthenticatedPvtMode.DualFrequencyIonoFree, fix.Mode);
        Assert.InRange(fix.ReceiverClockBiasM, clockBiasM - 0.05, clockBiasM + 0.05);
    }

    /// <summary>Pseudoranges generated with the same model the solver inverts (light time, Sagnac, satellite clock, troposphere).</summary>
    private static List<RawxMeasurement> SyntheticMeasurements(IReadOnlyDictionary<int, AuthenticatedEphemeris> auth,
        (double Lat, double Lon, double H) truth, double tRx, double clockBiasM, Func<int, int> cno)
    {
        var meas = new List<RawxMeasurement>();
        var truthEcef = Geodesy.LlhToEcef(truth.Lat, truth.Lon, truth.H);
        foreach (var eph in auth.Values.Select(a => a.Ephemeris))
        {
            double range = 2.3e7;
            for (int i = 0; i < 10; i++)
            {
                double tTx = tRx - range / GalileoPvtSolver.SpeedOfLight;
                tTx -= GalileoPvtSolver.SatelliteClock(eph, tTx, AuthenticatedPvtMode.DualFrequencyIonoFree);
                var p = GalileoPvtSolver.SatellitePosition(eph, tTx, out double rel);
                double clk = (GalileoPvtSolver.SatelliteClock(eph, tTx, AuthenticatedPvtMode.DualFrequencyIonoFree) + rel) * GalileoPvtSolver.SpeedOfLight;
                double tau = Dist(p, truthEcef) / GalileoPvtSolver.SpeedOfLight;
                double ang = 7.2921151467e-5 * tau;
                var pr = new[] { Math.Cos(ang) * p[0] + Math.Sin(ang) * p[1], -Math.Sin(ang) * p[0] + Math.Cos(ang) * p[1], p[2] };
                double el = Geodesy.Elevation(truthEcef, pr, truth.Lat * Math.PI / 180, truth.Lon * Math.PI / 180);
                double s = Math.Sin(el);
                double tropo = 2.3 * Math.Exp(-0.116e-3 * truth.H) * 1.001 / Math.Sqrt(0.002001 + s * s);
                range = Dist(pr, truthEcef) + clockBiasM - clk + tropo;
                if (i == 9 && el < 10 * Math.PI / 180) range = double.NaN;
            }
            if (double.IsNaN(range)) continue;
            meas.Add(new RawxMeasurement(2, eph.Svid, 0, range, 0, 0, cno(eph.Svid), 0.5, true));
            meas.Add(new RawxMeasurement(2, eph.Svid, 5, range, 0, 0, cno(eph.Svid), 0.5, true)); // no ionosphere: E1 == E5b
        }
        return meas;
    }

    /// <summary>
    /// Audit F11: with the floor lowered to 30 dB-Hz, a fix that uses 30-34 dB-Hz signals is approximate (amber) and
    /// says so in the log; with the default 35 dB-Hz floor those satellites are left out and the fix is not approximate.
    /// </summary>
    [Fact]
    public void WeakSignalsUsed_MakeTheFixApproximate_WhateverTheFloor()
    {
        var auth = ReplayPhoneSession(capture: "s22_zedf9p_e1b_inav_slowmac.csv").Verifier.GetAuthenticatedEphemerides();
        var truth = (Lat: 30.0, Lon: 40.0, H: 250.0); // all six satellites up, as in the sweep below
        double tRx = auth.Values.Max(a => a.Ephemeris.Toe) + 600;
        var all = SyntheticMeasurements(auth, truth, tRx, 0, _ => 40).Select(m => m.SvId).Distinct().OrderBy(v => v).ToList();
        Assert.True(all.Count >= 6, "need six visible satellites so that four strong ones remain");
        var weak = all.Take(2).ToHashSet();
        var meas = SyntheticMeasurements(auth, truth, tRx, 0, svid => weak.Contains(svid) ? (svid % 2 == 0 ? 30 : 34) : 40);
        var epoch = new RawxEpoch(tRx, 1424 + 1024, 18, true, meas, DateTimeOffset.UtcNow);

        var low = new GalileoPvtSolver { MinCnoDbHz = 30 }.Solve(epoch, auth, receiverReference: null, out var reason);
        Assert.True(low is not null, reason);
        Assert.True(low!.Approximate);
        Assert.Equal(weak.OrderBy(v => v), low.WeakSvids!);
        Assert.Equal(30, low.MinCnoDbHz);
        Assert.Contains(" · min C/N0 30 dB-Hz · weak signals used: ", low.CnoText);
        Assert.EndsWith(" · approximate (weak signals)", low.CnoText);
        Assert.False(PositionTrust.IsAdmissible(low));

        var standard = new GalileoPvtSolver().Solve(epoch, auth, receiverReference: null, out reason);
        Assert.True(standard is not null, reason);
        Assert.False(standard!.Approximate);
        Assert.Equal(" · min C/N0 35 dB-Hz", standard.CnoText);
        Assert.DoesNotContain(standard.UsedSvids, weak.Contains);
    }

    /// <summary>
    /// Audit F27 (B4-05), as on Android: four satellites also give E5b but one E5b range is poor, so only three
    /// iono-free combinations are usable; the six E1 ranges still give a fix, labelled E1 without iono model.
    /// </summary>
    [Fact]
    public void PoorE5b_FallsBackToAnE1FixInsteadOfNoFix()
    {
        var auth = ReplayPhoneSession(capture: "s22_zedf9p_e1b_inav_slowmac.csv").Verifier.GetAuthenticatedEphemerides();
        var place = (Lat: 30.0, Lon: 40.0, H: 250.0);
        double tRx = auth.Values.Max(a => a.Ephemeris.Toe) + 600;
        var all = SyntheticMeasurements(auth, place, tRx, 0, _ => 40);
        var svids = all.Select(m => m.SvId).Distinct().OrderBy(v => v).ToList();
        Assert.Equal(6, svids.Count);
        var withE5b = svids.Take(4).ToList();
        var meas = all
            .Where(m => m.SigId == 0 || withE5b.Contains(m.SvId))
            .Select(m => m.SigId == 5 && m.SvId == withE5b[0] ? m with { PseudorangeStdevM = 100 } : m)
            .ToList();
        var epoch = new RawxEpoch(tRx, 1424 + 1024, 18, true, meas, DateTimeOffset.UtcNow);

        var fix = new GalileoPvtSolver().Solve(epoch, auth, receiverReference: null, out var reason);
        Assert.True(fix is not null, reason);
        Assert.Equal(AuthenticatedPvtMode.SingleFrequencyE1NoIono, fix!.Mode);
        Assert.Equal(svids, fix.UsedSvids.OrderBy(v => v));

        var good = all.Where(m => m.SigId == 0 || withE5b.Contains(m.SvId)).ToList();
        var dual = new GalileoPvtSolver().Solve(new RawxEpoch(tRx, 1424 + 1024, 18, true, good, DateTimeOffset.UtcNow),
            auth, receiverReference: null, out reason);
        Assert.True(dual is not null, reason);
        Assert.Equal(AuthenticatedPvtMode.DualFrequencyIonoFree, dual!.Mode);
    }

    /// <summary>
    /// Audit B4-01/B4-02 sweep, as on Android: the six ephemerides of the slow-MAC capture seen from a synthetic place
    /// where all six are up (30 N, 40 E, 250 m); every set of 5 and 6 satellites, one E1 range pushed by +-100 m. A fix
    /// that would be shown green must not be more than 100 m off after the solver removed a satellite.
    /// </summary>
    [Fact]
    public void OneFaultyRange_NeverGivesAGreenFixFarOffAfterAnExclusion()
    {
        var auth = ReplayPhoneSession(capture: "s22_zedf9p_e1b_inav_slowmac.csv").Verifier.GetAuthenticatedEphemerides();
        var place = (Lat: 30.0, Lon: 40.0, H: 250.0);
        var placeEcef = Geodesy.LlhToEcef(place.Lat, place.Lon, place.H);
        double tRx = auth.Values.Max(a => a.Ephemeris.Toe) + 600;
        const AuthenticatedPvtMode e1 = AuthenticatedPvtMode.SingleFrequencyE1NoIono;
        var clean = new Dictionary<int, double>();
        foreach (var eph in auth.Values.Select(a => a.Ephemeris))
        {
            double range = 2.3e7, el = 0;
            for (int i = 0; i < 10; i++)
            {
                double tTx = tRx - range / GalileoPvtSolver.SpeedOfLight;
                tTx -= GalileoPvtSolver.SatelliteClock(eph, tTx, e1);
                var p = GalileoPvtSolver.SatellitePosition(eph, tTx, out double rel);
                double clk = (GalileoPvtSolver.SatelliteClock(eph, tTx, e1) + rel) * GalileoPvtSolver.SpeedOfLight;
                double ang = 7.2921151467e-5 * Dist(p, placeEcef) / GalileoPvtSolver.SpeedOfLight;
                var pr = new[] { Math.Cos(ang) * p[0] + Math.Sin(ang) * p[1], -Math.Sin(ang) * p[0] + Math.Cos(ang) * p[1], p[2] };
                el = Geodesy.Elevation(placeEcef, pr, place.Lat * Math.PI / 180, place.Lon * Math.PI / 180);
                double s = Math.Sin(el);
                double tropo = 2.3 * Math.Exp(-0.116e-3 * place.H) * 1.001 / Math.Sqrt(0.002001 + s * s);
                range = Dist(pr, placeEcef) + 12_345.6 - clk + tropo;
            }
            if (el >= 10 * Math.PI / 180)
                clean[eph.Svid] = range;
        }
        Assert.Equal(6, clean.Count);

        var svids = clean.Keys.OrderBy(v => v).ToList();
        int cases = 0, ambiguous = 0, greenFarAfterExclusion = 0, greenFarWithoutExclusion = 0;
        foreach (int size in new[] { 5, 6 })
            foreach (var subset in Subsets(svids, size))
                for (int i = 0; i < subset.Count; i++)
                {
                    double shift = i % 2 == 0 ? 100 : -100;
                    var meas = subset.Select(sv => new RawxMeasurement(2, sv, 0, clean[sv] + (sv == subset[i] ? shift : 0), 0, 0, 40, 0.5, true)).ToList();
                    var fix = new GalileoPvtSolver().Solve(new RawxEpoch(tRx, 1424 + 1024, 18, true, meas, DateTimeOffset.UtcNow), auth, null, out _);
                    if (fix is null)
                        continue;
                    cases++;
                    double error = Dist(Geodesy.LlhToEcef(fix.LatitudeDeg, fix.LongitudeDeg, fix.HeightM), placeEcef);
                    if (fix.Consistency == PvtConsistency.Ambiguous)
                        ambiguous++;
                    if (fix.Consistency == PvtConsistency.Passed && fix.Pdop <= PositionTrust.MaxPdop && error > 100)
                    {
                        if (fix.FaultExcludedSvids is { Count: > 0 }) greenFarAfterExclusion++;
                        else greenFarWithoutExclusion++;
                    }
                }
        output.WriteLine($"fault sweep: {cases} fixes, {ambiguous} ambiguous, green >100 m: {greenFarAfterExclusion} after an exclusion, {greenFarWithoutExclusion} with none");
        Assert.True(cases > 0);
        Assert.True(ambiguous > 0);
        Assert.Equal(0, greenFarAfterExclusion);
    }

    private static IEnumerable<List<int>> Subsets(List<int> items, int k) => k == 0
        ? new[] { new List<int>() }
        : items.SelectMany((item, i) => Subsets(items.Skip(i + 1).ToList(), k - 1).Select(rest => new List<int> { item }.Concat(rest).ToList()));

    [Fact]
    public void LatePagesInUsbBurst_DoNotDropTheCollectedDsmKroot()
    {
        // USB burst, as seen on the iPad on 2026-12-11: two pages without a time word arrive 5 s late and are placed by
        // their arrival time in a later slot. The DSM-KROOT bytes collected so far must survive it: before 2026-12-18
        // one wrong byte dropped them all, and this capture then ended without a verified KROOT.
        var clock = new GstClockService();
        clock.ApplyExternalNetworkUtc(DateTimeOffset.UtcNow.AddSeconds(-CapturePcClockAheadSeconds), "test (capture PC offset)");
        var verifier = new OsnmaLiveVerifier(clock);
        verifier.LoadEuspaXmlKeys(FixturePath(EuspaMerkleXml), FixturePath(EuspaPublicKeyXml));

        var capture = LoadCapture().ToList();
        const int burstAt = 120;
        var start = capture[0].Arrival;
        // One burst per satellite: its first two pages after 120 s arrive 5 s late (if neither carries a time word)
        var moved = new HashSet<int>();
        foreach (var svid in capture.Select(c => c.Page.Svid).Distinct())
        {
            var idx = capture.Select((c, i) => (c, i))
                .Where(x => x.c.Page.Svid == svid && (x.c.Arrival - start).TotalSeconds >= burstAt)
                .Select(x => x.i).Take(2).ToList();
            if (idx.Count == 2 && idx.All(i => capture[i].Page.DecodedGst is null && capture[i].Page.DecodedTowOnly is null))
                moved.UnionWith(idx);
        }
        var delivered = capture.Select((c, i) => moved.Contains(i) ? (Arrival: c.Arrival.AddSeconds(5.1), c.Page) : c)
            .OrderBy(c => c.Arrival).ToList();
        Assert.True(moved.Count >= 4, $"{moved.Count} pages moved");
        foreach (var (arrival, page) in delivered)
            verifier.IngestPage(page, nowUtcOverride: arrival);

        var summary = verifier.GetSummary(hasAnyInavMessages: true, nowUtcOverride: delivered[^1].Arrival);
        Assert.True(summary.HasVerifiedKroot, summary.DetailText);
    }

    [Fact]
    public void AuthenticatedPvt_UnauthenticatedSatellitesAreNeverUsed()
    {
        var auth = ReplayWithRealKey().GetAuthenticatedEphemerides();
        // Measurements only for satellites without an authenticated ephemeris
        var meas = Enumerable.Range(1, 36).Where(s => !auth.ContainsKey(s))
            .Select(s => new RawxMeasurement(2, s, 0, 2.3e7, 0, 0, 40, 0.5, true)).ToList();
        var epoch = new RawxEpoch(auth.Values.Max(a => a.Ephemeris.Toe), 2448, 18, true, meas, DateTimeOffset.UtcNow);
        Assert.Null(new GalileoPvtSolver().Solve(epoch, auth, null, out var reason));
        Assert.Contains("0 authenticated", reason);
    }

    [Fact]
    public void AuthenticatedPvt_WeakSignalsAreExcluded()
    {
        var auth = ReplayWithRealKey().GetAuthenticatedEphemerides();
        var meas = auth.Keys.SelectMany(s => new[]
        {
            new RawxMeasurement(2, s, 0, 2.3e7, 0, 0, 28, 0.5, true),
            new RawxMeasurement(2, s, 5, 2.3e7, 0, 0, 28, 0.5, true)
        }).ToList();
        var epoch = new RawxEpoch(auth.Values.Max(a => a.Ephemeris.Toe), 2448, 18, true, meas, DateTimeOffset.UtcNow);
        Assert.Null(new GalileoPvtSolver().Solve(epoch, auth, null, out var reason));
        Assert.Contains("weak", reason);
    }

    private static double Dist(double[] a, double[] b) =>
        Math.Sqrt((a[0] - b[0]) * (a[0] - b[0]) + (a[1] - b[1]) * (a[1] - b[1]) + (a[2] - b[2]) * (a[2] - b[2]));

    private static OsnmaLiveVerifier ReplayWithRealKey()
    {
        var clock = new GstClockService();
        clock.ApplyExternalNetworkUtc(DateTimeOffset.UtcNow.AddSeconds(-CapturePcClockAheadSeconds), "test (capture PC offset)");
        var verifier = new OsnmaLiveVerifier(clock);
        verifier.LoadEuspaXmlKeys(FixturePath(EuspaMerkleXml), FixturePath(EuspaPublicKeyXml));
        foreach (var (arrival, page) in LoadCapture())
            verifier.IngestPage(page, nowUtcOverride: arrival);
        return verifier;
    }

    /// <summary>
    /// The ZED-F9P capture with a KROOT from the start, without the pages for which lost(svid, page slot) is true; those of
    /// early(...) also arrive one page before.
    /// </summary>
    private OsnmaLiveSummary ReplayLosing(Func<int, int, bool> lost, Func<int, int, bool>? early = null, bool tamper = false, double clockAheadSeconds = CapturePcClockAheadSeconds)
    {
        var clock = new GstClockService();
        clock.ApplyExternalNetworkUtc(DateTimeOffset.UtcNow.AddSeconds(-clockAheadSeconds), "test");
        var verifier = new OsnmaLiveVerifier(clock);
        Assert.True(verifier.ApplyAssistMaterial(BuildTestSignedLiveDsmKroot(), isAssistedSource: false));
        var placing = new OsnmaLiveVerifier(new GstClockService()); // gives the slot of every page of the full capture
        DateTimeOffset last = default;
        foreach (var (arrival, original) in LoadCapture())
        {
            var page = original;
            int slot = placing.IngestPage(page, nowUtcOverride: arrival) is { } gst ? (int)(gst.TotalSeconds % 30 / 2) : -1;
            last = arrival;
            if (slot >= 0 && lost(page.Svid, slot))
                continue;
            if (tamper && page.Svid == 3 && page.WordType == 1)
            {
                var data = (byte[])page.Data128Bytes.Clone();
                data[6] ^= 0x01;
                page = GalileoINavParser.TryParseUbxSfrbxPayload(3,
                    GalileoINavParser.BuildUbxSfrbxPayloadWords(data, page.HkrootByte, page.MackBytes, page.SarBits, page.SspByte))!;
            }
            if (early?.Invoke(page.Svid, slot) == true)
                verifier.IngestPage(page, nowUtcOverride: arrival.AddSeconds(-2));
            verifier.IngestPage(page, nowUtcOverride: arrival);
        }
        var s = verifier.GetSummary(hasAnyInavMessages: true, nowUtcOverride: last);
        output.WriteLine($"subframes={s.AssembledSubframes} keys={s.VerifiedTeslaKeys} rejected={s.RejectedTeslaKeys} tags={s.VerifiedTags} failed={s.FailedTags} inconclusive={s.InconclusiveTags}");
        return s;
    }

    /// <summary>Both slots carry part of the key and no ephemeris word: each satellite loses one, so none is ever complete.</summary>
    private static bool Slot13Or14(int svid, int slot) => slot == 13 + Math.Max(0, Array.IndexOf([3, 5, 13, 15, 23, 27], svid)) % 2;

    [Fact]
    public void IncompleteSubframes_AuthenticateWithPiecesOfSeveralSatellites()
    {
        var s = ReplayLosing(Slot13Or14);
        Assert.Equal(0, s.AssembledSubframes);
        Assert.True(s.VerifiedTeslaKeys >= 5, $"keys {s.VerifiedTeslaKeys}");
        Assert.True(s.VerifiedTags > 0);
        Assert.Equal((0, 0), (s.FailedTags, s.RejectedTeslaKeys));
    }

    [Fact]
    public void KeyPageMissingOnEverySatellite_GivesNoKey()
    {
        var s = ReplayLosing((_, slot) => slot == 12);
        Assert.Equal((0, 0, 0, 0), (s.VerifiedTeslaKeys, s.VerifiedTags, s.FailedTags, s.RejectedTeslaKeys));
    }

    [Fact]
    public void IncompleteSubframes_NeverAuthenticateTamperedData_NorRaiseTheAlarm()
    {
        var s = ReplayLosing(Slot13Or14, tamper: true);
        Assert.True(s.VerifiedTags > 0);
        Assert.DoesNotContain(3, s.AuthenticatedSvids);
        Assert.True(s.InconclusiveTags > 0);
        Assert.Equal(0, s.FailedTags);
        // With complete subframes the same change is a failure
        Assert.True(ReplayLosing((_, _) => false, tamper: true).FailedTags > 0);
    }

    [Fact]
    public void IncompleteSubframes_ReplayedLate_AreNotAuthenticated()
    {
        var s = ReplayLosing(Slot13Or14, clockAheadSeconds: -600);
        Assert.Equal((0, 0), (s.VerifiedTeslaKeys, s.VerifiedTags));
    }

    [Fact]
    public void PageInTheSlotOfALostOne_IsNoAlarm()
    {
        // Slot 11 (word type 3, which has no time of its own) also delivered at the time of the lost slot 10
        var s = ReplayLosing((svid, slot) => svid == 3 && slot == 10, early: (svid, slot) => svid == 3 && slot == 11);
        Assert.True(s.VerifiedTags > 0);
        Assert.Equal((0, 0), (s.FailedTags, s.RejectedTeslaKeys));
    }

    [Fact]
    public void Captures_GiveTheSameTagsAsAndroidAndTheCertifier()
    {
        Assert.Equal(31, ReplayWithRealKey().GetSummary(true).VerifiedTags);
        Assert.Equal(51, ReplayPhoneSession().Verifier.GetSummary(true).VerifiedTags);
        var slowMac = ReplayPhoneSession(capture: "s22_zedf9p_e1b_inav_slowmac.csv").Verifier.GetSummary(true);
        Assert.Equal((97, 17, 0), (slowMac.VerifiedTags, slowMac.VerifiedSlowMacTags, slowMac.FailedTags));
    }

    [Fact]
    public void LiveCapture_TamperedEphemeris_IsDetectedAsTagFailure()
    {
        // Flip one bit of M0 in every E03 WT1 page after the first two (CRC recomputed, so the page still looks valid)
        int seen = 0;
        ParsedGalileoINavPage Tamper(ParsedGalileoINavPage p)
        {
            if (p.Svid != 3 || p.WordType != 1 || ++seen <= 2)
                return p;
            var data = (byte[])p.Data128Bytes.Clone();
            data[6] ^= 0x01;
            var words = GalileoINavParser.BuildUbxSfrbxPayloadWords(data, p.HkrootByte, p.MackBytes, p.SarBits, p.SspByte);
            return GalileoINavParser.TryParseUbxSfrbxPayload(p.Svid, words)!;
        }

        var (verifier, lastArrival) = Replay(BuildTestSignedLiveDsmKroot(), Tamper);

        var summary = verifier.GetSummary(hasAnyInavMessages: true, nowUtcOverride: lastArrival);
        Assert.True(summary.FailedTags > 0);
        Assert.Equal(OsnmaReceptionStatus.TamperDetected, summary.Status);
        Assert.Contains(summary.SatelliteStatuses, s => s.Svid == 3 && s.FailedTags > 0);
    }

    private static (OsnmaLiveVerifier Verifier, DateTimeOffset LastArrival) Replay(
        OsnmaAssistMaterial? publicKeyAndDsm,
        Func<ParsedGalileoINavPage, ParsedGalileoINavPage>? transform = null)
    {
        var clock = new GstClockService();
        // Independent (network) clock = true time: the capture PC clock was ~7.7 s fast.
        clock.ApplyExternalNetworkUtc(DateTimeOffset.UtcNow.AddSeconds(-CapturePcClockAheadSeconds), "test (capture PC offset)");

        var verifier = new OsnmaLiveVerifier(clock);
        if (publicKeyAndDsm is not null)
            Assert.True(verifier.ApplyAssistMaterial(publicKeyAndDsm, isAssistedSource: false));

        DateTimeOffset last = default;
        foreach (var (arrival, page) in LoadCapture())
        {
            var p = transform is null ? page : transform(page);
            verifier.IngestPage(p, nowUtcOverride: arrival);
            last = arrival;
        }
        return (verifier, last);
    }

    private const string EuspaMerkleXml = "OSNMA_MerkleTree_20251210100000_newPKID_2.xml";
    private const string EuspaPublicKeyXml = "OSNMA_PublicKey_20251210100000_newPKID_2.xml";

    /// <summary>
    /// Replays a live phone session (Galaxy S22 + ZED-F9P, 29-byte pages: 228 bits, MSB first) with the real EUSPA keys.
    /// </summary>
    private static (OsnmaLiveVerifier Verifier, DateTimeOffset Last) ReplayPhoneSession(
        Func<ParsedGalileoINavPage, bool>? isLost = null, string capture = "s22_zedf9p_inav_e18_dummy_tags.csv",
        Func<ParsedGalileoINavPage, DateTimeOffset, ParsedGalileoINavPage?>? transform = null)
    {
        var clock = new GstClockService();
        clock.ApplyExternalNetworkUtc(DateTimeOffset.UtcNow, "test");
        var verifier = new OsnmaLiveVerifier(clock);
        verifier.LoadEuspaXmlKeys(FixturePath(EuspaMerkleXml), FixturePath(EuspaPublicKeyXml));
        var last = default(DateTimeOffset);
        foreach (var line in File.ReadLines(FixturePath(capture)))
        {
            if (line.Length == 0 || line[0] == '#')
                continue;
            var f = line.Split(',');
            last = long.TryParse(f[0], NumberStyles.None, CultureInfo.InvariantCulture, out long ms)
                ? DateTimeOffset.FromUnixTimeMilliseconds(ms)
                : DateTimeOffset.Parse(f[0], CultureInfo.InvariantCulture);
            // The phone page has two 114-bit halves without the 6 tail bits: put each one at the start of 120 bits
            var phonePage = Convert.FromHexString(f[2]);
            var fullPage = new byte[30];
            for (int i = 0; i < 228; i++)
            {
                int to = i < 114 ? i : i + 6;
                if ((phonePage[i >> 3] >> (7 - (i & 7)) & 1) != 0)
                    fullPage[to >> 3] |= (byte)(0x80 >> (to & 7));
            }
            var page = GalileoINavParser.TryParseFull240BitPage(int.Parse(f[1], CultureInfo.InvariantCulture), fullPage);
            Assert.NotNull(page);
            if (transform is not null)
                page = transform(page, last);
            if (page is not null && isLost?.Invoke(page) != true)
                verifier.IngestPage(page, nowUtcOverride: last);
        }
        return (verifier, last);
    }

    [Fact]
    public void DummyTagsOfAnOutOfServiceSatellite_AreNotTampering()
    {
        var (verifier, last) = ReplayPhoneSession();
        var summary = verifier.GetSummary(hasAnyInavMessages: true, nowUtcOverride: last);
        Assert.Equal(OsnmaReceptionStatus.Authenticated, summary.Status);
        Assert.Equal(0, summary.FailedTags);
        Assert.True(summary.VerifiedTags > 20, $"tags {summary.VerifiedTags}");
        Assert.DoesNotContain(18, summary.AuthenticatedSvids);
        Assert.Contains(verifier.DrainEvents(), e => e.Kind == OsnmaLiveEventKind.TagDummy && e.Message.Contains("E18"));
    }

    [Fact]
    public void Kroot_IsVerifiedWithoutAnyCompleteSubframe()
    {
        // One page of every subframe is lost, a different one per satellite (not word type 4, which identifies the block)
        int[] lost = [1, 2, 3, 5, 6];
        var (verifier, last) = ReplayPhoneSession(p => p.WordType == lost[p.Svid % 5]);
        var summary = verifier.GetSummary(hasAnyInavMessages: true, nowUtcOverride: last);
        Assert.Equal(0, summary.AssembledSubframes);
        Assert.True(summary.HasVerifiedKroot);
    }

    /// <summary>
    /// Audit F19: when Galileo's status turns to "Don't use", nothing authenticated earlier counts any longer. The
    /// capture's NMA header is changed from 0x92 to 0xD2 for its last 220 seconds (the phone lost many pages: none of
    /// those subframes is complete).
    /// </summary>
    [Fact]
    public void DontUseStatus_DiscardsEverythingAuthenticatedBefore()
    {
        const string capture = "s22_zedf9p_e1b_inav_slowmac.csv";
        var from = ReplayPhoneSession(capture: capture).Last.AddSeconds(-220);
        var (before, _) = ReplayPhoneSession(capture: capture, transform: (p, at) => at < from ? p : null);
        Assert.True(before.GetAuthenticatedEphemerides().Count >= 4);

        var (verifier, last) = ReplayPhoneSession(capture: capture, transform: (p, at) => at < from || p.HkrootByte != 0x92
            ? p
            : GalileoINavParser.TryParseUbxSfrbxPayload(p.Svid,
                GalileoINavParser.BuildUbxSfrbxPayloadWords(p.Data128Bytes, 0xD2, p.MackBytes, p.SarBits, p.SspByte)));
        Assert.Empty(verifier.GetAuthenticatedEphemerides());
        Assert.Empty(verifier.GetSummary(true, nowUtcOverride: last).AuthenticatedSvids);
        Assert.Single(verifier.DrainEvents(), e => e.Kind == OsnmaLiveEventKind.OsnmaDontUse);
    }

    /// <summary>
    /// The six ephemerides authenticated from the slow-MAC capture, with the issues of data the shared position cases were
    /// calculated with (IODNAV in make_pvt_cases.py). At the end of the capture the verifier has authenticated a newer one
    /// of E15.
    /// </summary>
    internal static IReadOnlyDictionary<int, AuthenticatedEphemeris> SlowMacEphemerides()
    {
        const string capture = "s22_zedf9p_e1b_inav_slowmac.csv";
        var full = ReplayPhoneSession(capture: capture);
        var result = new Dictionary<int, AuthenticatedEphemeris>(full.Verifier.GetAuthenticatedEphemerides());
        Assert.Equal(56, result[15].Ephemeris.IodNav);
        for (int seconds = 30; result[15].Ephemeris.IodNav != 50; seconds += 30)
        {
            Assert.True(seconds < 600, "E15 IODNAV 50 not found");
            var until = full.Last.AddSeconds(-seconds);
            var earlier = ReplayPhoneSession(capture: capture, transform: (p, at) => at < until ? p : null).Verifier.GetAuthenticatedEphemerides();
            if (earlier.TryGetValue(15, out var e15))
                result[15] = e15;
        }
        Assert.All(result.Where(kv => kv.Key != 15), kv => Assert.Equal(56, kv.Value.Ephemeris.IodNav));
        return result;
    }

    private static string FixturePath(string name) => Path.Combine(AppContext.BaseDirectory, "Fixtures", name);

    private static IEnumerable<(DateTimeOffset Arrival, ParsedGalileoINavPage Page)> LoadCapture()
    {
        var path = FixturePath("zedf9p_e1b_sfrbx_live.csv");
        foreach (var line in File.ReadLines(path))
        {
            if (line.Length == 0 || line[0] == '#')
                continue;
            var f = line.Split(',');
            var arrival = DateTimeOffset.FromUnixTimeMilliseconds(long.Parse(f[0], CultureInfo.InvariantCulture));
            var page = GalileoINavParser.TryParseUbxSfrbxPayload(int.Parse(f[1], CultureInfo.InvariantCulture), Convert.FromHexString(f[2]));
            Assert.NotNull(page);
            yield return (arrival, page);
        }
    }

    /// <summary>
    /// Re-signs the live DSM-KROOT content with a throw-away test key (the EUSPA key is not available in tests),
    /// so the whole chain ECDSA -> KROOT -> live TESLA keys -> live tags runs on real broadcast data.
    /// </summary>
    private static OsnmaAssistMaterial BuildTestSignedLiveDsmKroot()
    {
        using var ecdsa = ECDsa.Create(ECCurve.NamedCurves.nistP256);
        var q = ecdsa.ExportParameters(false).Q;
        string pk = ((q.Y![^1] & 1) == 0 ? "02" : "03") + Convert.ToHexString(q.X!);

        var m = Convert.FromHexString(LiveKrootSignedMessageHex);
        var ds = ecdsa.SignData(m, HashAlgorithmName.SHA256, DSASignatureFormat.IeeeP1363FixedFieldConcatenation);
        var pdk = SHA256.HashData([.. m, .. ds]).AsSpan(0, 11).ToArray();
        byte[] dsm = [LiveDsmKrootByte0, .. m.AsSpan(1).ToArray(), .. ds, .. pdk];
        Assert.Equal(104, dsm.Length);

        return new OsnmaAssistMaterial(
            PublicKeyId: 2,
            PublicKeyCompressedHex: pk,
            DsmKrootHex: Convert.ToHexString(dsm),
            NmaHeaderByte: 0x92,
            Source: "Test key");
    }
}
