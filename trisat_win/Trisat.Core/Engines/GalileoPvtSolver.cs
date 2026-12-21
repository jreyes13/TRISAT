using System;
using System.Collections.Generic;
using System.Linq;
using Trisat.Core.Models;

namespace Trisat.Core.Engines;

/// <summary>
/// Galileo-only single-point position (least squares on pseudoranges) that uses ONLY satellites whose ephemeris and
/// clock (I/NAV words 1..5) were authenticated by OSNMA. Orbits follow the Galileo OS SIS ICD v2.1 (Section 5.1).
///
/// Measurements: UBX-RXM-RAWX pseudoranges. With E1 and E5b on at least four authenticated satellites the
/// ionosphere-free combination is used (the I/NAV clock refers to that combination, so no BGD is needed); otherwise
/// E1 alone with BGD(E1,E5b) and no ionospheric model (several metres worse). A simple standard-atmosphere
/// troposphere model and the Sagnac correction are applied.
///
/// What is and is not authenticated: OSNMA authenticates the navigation data (orbits, clocks, health). The
/// pseudoranges are receiver measurements and are not cryptographically protected.
/// </summary>
public sealed class GalileoPvtSolver
{
    public const double SpeedOfLight = 299_792_458.0;
    private const double Mu = 3.986004418e14;
    private const double OmegaEarth = 7.2921151467e-5;
    private const double RelativisticF = -4.442807309e-10;
    private const double FreqE1 = 1575.42e6;
    private const double FreqE5b = 1207.14e6;
    internal const double MaxEphemerisAgeSeconds = 4 * 3600;
    private const int GpsToGstWeekOffset = 1024;

    public double ElevationMaskDeg { get; init; } = 10.0;

    /// <summary>
    /// Signals weaker than this are not used. On a live capture with an obstructed sky, 35 dB-Hz removed the weak,
    /// reflected signals (median 9 m, worst 18 m against the receiver; 25 dB-Hz gave errors up to 40 m).
    /// </summary>
    public int MinCnoDbHz { get; init; } = StrongCnoDbHz;

    /// <summary>Used signals below this make the fix approximate (amber), whatever <see cref="MinCnoDbHz"/> is (audit F11).</summary>
    public const int StrongCnoDbHz = 35;

    /// <summary>
    /// Measurements whose receiver-reported standard deviation (after the iono-free combination) exceeds this are
    /// excluded: on a live capture they were the weak, reflected signals that biased the fix by 50-120 m.
    /// </summary>
    public double MaxPseudorangeSigmaM { get; init; } = 2.0;

    /// <summary>Elevation-dependent noise floor (m at zenith) added to the receiver's own pseudorange sigma.</summary>
    public double ElevationNoiseFloorM { get; init; } = 0.5;

    /// <summary>
    /// Computes a fix, or returns null with a reason when fewer than four usable authenticated satellites are available
    /// or the solution does not converge.
    /// </summary>
    public AuthenticatedPositionFix? Solve(
        RawxEpoch epoch,
        IReadOnlyDictionary<int, AuthenticatedEphemeris> authenticated,
        (double LatDeg, double LonDeg, double HeightM)? receiverReference,
        out string reason)
    {
        reason = string.Empty;
        double tRx = epoch.RcvTowSeconds; // GST and GPS share the second; only the week numbering differs
        int gstWeek = epoch.Week - GpsToGstWeekOffset;

        // 1. Collect E1 / E5b pseudoranges of authenticated, healthy satellites with a current ephemeris
        var candidates = new List<(GalileoEphemeris Eph, RawxMeasurement E1, RawxMeasurement? E5b)>();
        var excluded = new List<int>();
        foreach (var group in epoch.Measurements
                     .Where(m => m.GnssId == 2 && m.PseudorangeValid && m.PseudorangeM > 1e7 && m.PseudorangeM < 4e7)
                     .GroupBy(m => m.SvId))
        {
            if (!authenticated.TryGetValue(group.Key, out var auth))
                continue;
            var eph = auth.Ephemeris;
            if (!eph.IsHealthy || Math.Abs(WrapWeek(tRx - eph.Toe)) > MaxEphemerisAgeSeconds)
                continue;

            var e1 = group.FirstOrDefault(m => m.SigId is 0 or 1 && m.CnoDbHz >= MinCnoDbHz);
            var e5b = group.FirstOrDefault(m => m.SigId is 5 or 6 && m.CnoDbHz >= MinCnoDbHz);
            if (e1 is null)
            {
                excluded.Add(group.Key); // authenticated, but too weak to trust its range
                continue;
            }
            candidates.Add((eph, e1, e5b));
        }

        int dual = candidates.Count(c => c.E5b is not null);
        AuthenticatedPvtMode mode;
        List<(GalileoEphemeris Eph, double Range, double Sigma)> obs;
        if (dual >= 4)
        {
            mode = AuthenticatedPvtMode.DualFrequencyIonoFree;
            double g1 = FreqE1 * FreqE1, g2 = FreqE5b * FreqE5b;
            double k1 = g1 / (g1 - g2), k2 = g2 / (g1 - g2);
            obs = candidates.Where(c => c.E5b is not null)
                .Select(c => (c.Eph,
                    k1 * c.E1.PseudorangeM - k2 * c.E5b!.PseudorangeM,
                    Math.Sqrt(Math.Pow(k1 * c.E1.PseudorangeStdevM, 2) + Math.Pow(k2 * c.E5b.PseudorangeStdevM, 2))))
                .ToList();
        }
        else
        {
            mode = AuthenticatedPvtMode.SingleFrequencyE1NoIono;
            obs = candidates.Select(c => (c.Eph, c.E1.PseudorangeM, c.E1.PseudorangeStdevM)).ToList();
        }

        // Audit F27: when too few iono-free combinations are good enough but E1 alone has four, use E1 (the fix's mode
        // then says it has no ionospheric correction) instead of returning no fix.
        if (mode == AuthenticatedPvtMode.DualFrequencyIonoFree && obs.Count(o => o.Sigma <= MaxPseudorangeSigmaM) < 4)
        {
            var e1Only = candidates.Select(c => (c.Eph, c.E1.PseudorangeM, c.E1.PseudorangeStdevM)).ToList();
            if (e1Only.Count(o => o.PseudorangeStdevM <= MaxPseudorangeSigmaM) >= 4)
            {
                mode = AuthenticatedPvtMode.SingleFrequencyE1NoIono;
                obs = e1Only;
            }
        }

        if (obs.Count < 4)
        {
            reason = excluded.Count > 0
                ? $"{obs.Count} authenticated Galileo satellite(s) with strong enough signals (4 needed; weak: {FormatSvids(excluded)})"
                : $"{obs.Count} authenticated Galileo satellite(s) with pseudoranges (4 needed)";
            return null;
        }

        // 2. Drop measurements the receiver itself rates as poor (weak or reflected signals bias the fix by tens of metres)
        excluded.AddRange(obs.Where(o => o.Sigma > MaxPseudorangeSigmaM).Select(o => o.Eph.Svid));
        obs = obs.Where(o => o.Sigma <= MaxPseudorangeSigmaM).ToList();
        if (obs.Count < 4)
        {
            reason = $"only {obs.Count} authenticated satellite(s) with good-quality pseudoranges (weak: {FormatSvids(excluded)})";
            return null;
        }

        // 3. Satellite positions at transmission time (Earth rotation applied per iteration)
        var sats = new List<Sat>();
        foreach (var (eph, range, sigma) in obs)
        {
            double tTx = tRx - range / SpeedOfLight;
            double dt = SatelliteClock(eph, tTx, mode);
            tTx -= dt;
            var pos = SatellitePosition(eph, tTx, out double relativistic);
            dt = SatelliteClock(eph, tTx, mode) + relativistic;
            sats.Add(new Sat(eph.Svid, pos, dt * SpeedOfLight, range, sigma));
        }

        // 4. Weighted least squares with fault detection and exclusion (needs two or more redundant satellites)
        double[] start = receiverReference is { } r ? Geodesy.LlhToEcef(r.LatDeg, r.LonDeg, r.HeightM) : new double[3];
        var allSats = sats;
        var faultExcluded = new List<int>();
        Solution? sol;
        while (true)
        {
            sol = SolveWls(sats, start, out reason);
            if (sol is null)
                return null;
            int dof = sol.Used.Count - 4;
            if (dof < 2 || sol.ChiSquare <= ChiSquareThreshold(dof))
                break;
            // Exclude the satellite with the largest normalised residual and solve again
            int worst = sol.Used[Array.IndexOf(sol.NormalisedResiduals, sol.NormalisedResiduals.Max())].Svid;
            excluded.Add(worst);
            faultExcluded.Add(worst);
            sats = sats.Where(s => s.Svid != worst).ToList();
        }

        int finalDof = sol.Used.Count - 4;
        bool consistent = finalDof < 1 || sol.ChiSquare <= ChiSquareThreshold(finalDof);
        var consistency = consistent ? (finalDof >= 1 ? PvtConsistency.Passed : PvtConsistency.NotTestable) : PvtConsistency.Failed;

        // 5. Exclusion ambiguity. Removing the satellite with the largest residual can remove a healthy one and keep
        //    the faulty one. If another set that leaves out as many satellites also passes the test with a position
        //    far from this one, the data cannot tell which satellite was wrong.
        double? separation = null;
        if (consistency == PvtConsistency.Passed && faultExcluded.Count > 0)
        {
            if (faultExcluded.Count > MaxCheckedExclusions)
            {
                consistency = PvtConsistency.Ambiguous;
            }
            else
            {
                separation = AlternativeSeparationM(allSats, faultExcluded.ToHashSet(), sol.Position, start);
                if (separation > AmbiguitySeparationM)
                    consistency = PvtConsistency.Ambiguous;
            }
        }
        var x = sol.Position;
        var final = Geodesy.EcefToLlh(x);
        var (pdop, hdop, vdop) = Dops(sol.Used, x, final.Item1, final.Item2);
        if (pdop > MaxUsablePdop)
        {
            // Same cut-off as Android's WeakSignalPvtSolver (audit F10): no coordinates rather than amber ones
            reason = $"the satellites are too close together in the sky (PDOP above {MaxUsablePdop:F0})";
            return null;
        }

        double? hOff = null, vOff = null;
        if (receiverReference is { } rf)
        {
            var enu = Geodesy.EcefToEnu(Geodesy.LlhToEcef(rf.LatDeg, rf.LonDeg, rf.HeightM), x, final.Item1, final.Item2);
            hOff = Math.Sqrt(enu[0] * enu[0] + enu[1] * enu[1]);
            vOff = enu[2];
        }

        // A used signal below the strong floor makes the fix approximate, whatever floor was selected (audit F11)
        var weakSvids = sol.Used.Select(s => s.Svid).Where(svid =>
        {
            var c = candidates.FirstOrDefault(k => k.Eph.Svid == svid);
            if (c.Eph is null) return false;
            double cno = mode == AuthenticatedPvtMode.DualFrequencyIonoFree && c.E5b is not null
                ? Math.Min(c.E1.CnoDbHz, c.E5b.CnoDbHz) : c.E1.CnoDbHz;
            return cno < StrongCnoDbHz;
        }).OrderBy(v => v).ToList();

        return new AuthenticatedPositionFix(
            epoch.ReceivedUtc,
            new GstTime(gstWeek, (int)Math.Floor(tRx)),
            final.Item1 * 180 / Math.PI,
            final.Item2 * 180 / Math.PI,
            final.Item3,
            sol.ClockBiasM,
            sol.Used.Select(s => s.Svid).OrderBy(v => v).ToList(),
            mode,
            pdop, hdop, vdop,
            sol.ResidualRmsM,
            hOff, vOff,
            excluded.OrderBy(v => v).ToList(),
            consistency,
            faultExcluded.OrderBy(v => v).ToList(),
            separation,
            MinCnoDbHz,
            weakSvids);
    }

    /// <summary>
    /// Beyond this geometric PDOP the position can be kilometres off, so no fix is returned. Same value on Android
    /// (WeakSignalPvtSolver.MAX_USABLE_PDOP) and iOS/macOS. Between PositionTrust.MaxPdop (10) and this the fix is amber.
    /// </summary>
    public const double MaxUsablePdop = 20.0;

    /// <summary>
    /// Two solutions that both pass the residual test but lie further apart than this (3D) make the exclusion
    /// ambiguous. A screening value, not a validated error bound. Same values on Android and iOS/macOS.
    /// </summary>
    public const double AmbiguitySeparationM = 50.0;

    /// <summary>Above this many excluded satellites the alternatives are not searched and the fix is marked ambiguous.</summary>
    public const int MaxCheckedExclusions = 2;

    /// <summary>
    /// Largest distance from <paramref name="chosen"/> to a solution that leaves out as many satellites as
    /// <paramref name="dropped"/>, but not the same ones, and passes the residual test; null when none exists.
    /// </summary>
    private double? AlternativeSeparationM(List<Sat> all, HashSet<int> dropped, double[] chosen, double[] start)
    {
        double? largest = null;
        foreach (var drop in Combinations(all.Select(s => s.Svid).ToList(), dropped.Count))
        {
            if (dropped.SetEquals(drop))
                continue;
            var alt = SolveWls(all.Where(s => !drop.Contains(s.Svid)).ToList(), start, out _);
            if (alt is null)
                continue;
            int dof = alt.Used.Count - 4;
            if (dof < 1 || alt.ChiSquare > ChiSquareThreshold(dof))
                continue;
            double d = Distance(alt.Position, chosen);
            if (largest is null || d > largest)
                largest = d;
        }
        return largest;
    }

    private static IEnumerable<List<int>> Combinations(List<int> items, int k)
    {
        if (k == 0)
        {
            yield return new List<int>();
            yield break;
        }
        for (int i = 0; i < items.Count; i++)
            foreach (var rest in Combinations(items.Skip(i + 1).ToList(), k - 1))
                yield return new List<int> { items[i] }.Concat(rest).ToList();
    }

    private sealed record Sat(int Svid, double[] Pos, double ClockM, double Range, double SigmaRawx);

    private sealed record Solution(
        double[] Position, double ClockBiasM, List<Sat> Used, double[,] Covariance,
        double[] NormalisedResiduals, double ChiSquare, double ResidualRmsM);

    private Solution? SolveWls(List<Sat> sats, double[] start, out string reason)
    {
        reason = string.Empty;
        var x = (double[])start.Clone();
        double b = 0;
        List<(double[] H, double V, double Sigma, Sat S)> rows = new();
        double[,]? cov = null;
        for (int iter = 0; iter < 15; iter++)
        {
            bool positionKnown = Norm(x) > 6.0e6;
            var llh = positionKnown ? Geodesy.EcefToLlh(x) : (0.0, 0.0, 0.0);
            rows = new List<(double[] H, double V, double Sigma, Sat S)>();
            foreach (var s in sats)
            {
                var p = RotateEarth(s.Pos, OmegaEarth * Distance(s.Pos, x) / SpeedOfLight);
                double rho = Distance(p, x);
                double tropo = 0, sinEl = 1;
                if (positionKnown)
                {
                    double el = Geodesy.Elevation(x, p, llh.Item1, llh.Item2);
                    if (iter >= 2 && el < ElevationMaskDeg * Math.PI / 180)
                        continue;
                    tropo = Troposphere(el, llh.Item3);
                    sinEl = Math.Max(Math.Sin(el), 0.1);
                }
                // Measurement noise from the receiver's own estimate plus an elevation-dependent floor
                double sigma = Math.Sqrt(s.SigmaRawx * s.SigmaRawx + Math.Pow(ElevationNoiseFloorM / sinEl, 2));
                var h = new[] { (x[0] - p[0]) / rho, (x[1] - p[1]) / rho, (x[2] - p[2]) / rho, 1.0 };
                rows.Add((h, s.Range - (rho + b - s.ClockM + tropo), sigma, s));
            }

            if (rows.Count < 4)
            {
                reason = $"{rows.Count} usable authenticated satellite(s) above the {ElevationMaskDeg:F0}° mask (4 needed)";
                return null;
            }

            var (dx, c) = LeastSquares(rows.Select(rw => rw.H).ToList(), rows.Select(rw => rw.V).ToList(),
                rows.Select(rw => 1.0 / (rw.Sigma * rw.Sigma)).ToList());
            if (dx is null || c is null)
            {
                reason = "singular geometry";
                return null;
            }
            x[0] += dx[0]; x[1] += dx[1]; x[2] += dx[2]; b += dx[3];
            cov = c;
            if (iter >= 3 && Math.Sqrt(dx[0] * dx[0] + dx[1] * dx[1] + dx[2] * dx[2]) < 1e-3)
                break;
        }

        // Residuals at the converged state (the last linearisation is within millimetres of it)
        var residuals = rows.Select(rw =>
        {
            var p = RotateEarth(rw.S.Pos, OmegaEarth * Distance(rw.S.Pos, x) / SpeedOfLight);
            var llh = Geodesy.EcefToLlh(x);
            double el = Geodesy.Elevation(x, p, llh.Item1, llh.Item2);
            return rw.S.Range - (Distance(p, x) + b - rw.S.ClockM + Troposphere(el, llh.Item3));
        }).ToArray();
        var normalised = residuals.Select((v, i) => Math.Abs(v) / rows[i].Sigma).ToArray();
        double chi = normalised.Sum(v => v * v);
        double rms = Math.Sqrt(residuals.Sum(v => v * v) / residuals.Length);
        return new Solution(x, b, rows.Select(rw => rw.S).ToList(), cov!, normalised, chi, rms);
    }

    /// <summary>Chi-square threshold for a false-alarm probability of 0.1 %.</summary>
    private static double ChiSquareThreshold(int dof) => dof switch
    {
        1 => 10.83, 2 => 13.82, 3 => 16.27, 4 => 18.47, 5 => 20.52, 6 => 22.46, 7 => 24.32, 8 => 26.12,
        _ => dof + 3.09 * Math.Sqrt(2.0 * dof) + 3
    };

    private static string FormatSvids(IEnumerable<int> svids)
    {
        var list = svids.OrderBy(v => v).Select(v => $"E{v:D2}").ToList();
        return list.Count == 0 ? "none" : string.Join(",", list);
    }

    /// <summary>Satellite clock offset (s) without the relativistic term; E1-only users subtract BGD(E1,E5b).</summary>
    public static double SatelliteClock(GalileoEphemeris eph, double t, AuthenticatedPvtMode mode)
    {
        double dt = WrapWeek(t - eph.Toc);
        double clk = eph.Af0 + eph.Af1 * dt + eph.Af2 * dt * dt;
        return mode == AuthenticatedPvtMode.SingleFrequencyE1NoIono ? clk - eph.BgdE1E5bSeconds : clk;
    }

    /// <summary>ECEF position (m) at GST time of week <paramref name="t"/>; also returns the relativistic clock term (s).</summary>
    public static double[] SatellitePosition(GalileoEphemeris eph, double t, out double relativisticSeconds)
    {
        double a = eph.SqrtA * eph.SqrtA;
        double n0 = Math.Sqrt(Mu / (a * a * a));
        double tk = WrapWeek(t - eph.Toe);
        double n = n0 + eph.DeltaN;
        double m = eph.M0 + n * tk;
        double e = eph.Eccentricity;
        double ek = m;
        for (int i = 0; i < 30; i++)
        {
            double next = m + e * Math.Sin(ek);
            if (Math.Abs(next - ek) < 1e-14) { ek = next; break; }
            ek = next;
        }
        double sinE = Math.Sin(ek), cosE = Math.Cos(ek);
        double nu = Math.Atan2(Math.Sqrt(1 - e * e) * sinE, cosE - e);
        double phi = nu + eph.Omega;
        double sin2 = Math.Sin(2 * phi), cos2 = Math.Cos(2 * phi);
        double u = phi + eph.Cus * sin2 + eph.Cuc * cos2;
        double r = a * (1 - e * cosE) + eph.Crs * sin2 + eph.Crc * cos2;
        double inc = eph.I0 + eph.Cis * sin2 + eph.Cic * cos2 + eph.Idot * tk;
        double xp = r * Math.Cos(u), yp = r * Math.Sin(u);
        double omega = eph.Omega0 + (eph.OmegaDot - OmegaEarth) * tk - OmegaEarth * eph.Toe;
        double cosO = Math.Cos(omega), sinO = Math.Sin(omega), cosI = Math.Cos(inc);
        relativisticSeconds = RelativisticF * e * eph.SqrtA * sinE;
        return
        [
            xp * cosO - yp * cosI * sinO,
            xp * sinO + yp * cosI * cosO,
            yp * Math.Sin(inc)
        ];
    }

    internal static double WrapWeek(double dt)
    {
        if (dt > 302_400) dt -= 604_800;
        else if (dt < -302_400) dt += 604_800;
        return dt;
    }

    /// <summary>Standard-atmosphere zenith delay with a simple elevation mapping (metres).</summary>
    private static double Troposphere(double elevationRad, double heightM)
    {
        if (elevationRad <= 0) elevationRad = 0.05;
        double h = Math.Clamp(heightM, -500, 9000);
        double zenith = 2.3 * Math.Exp(-0.116e-3 * h);
        double s = Math.Sin(elevationRad);
        return zenith * 1.001 / Math.Sqrt(0.002001 + s * s);
    }

    private static double[] RotateEarth(double[] p, double angle)
    {
        double c = Math.Cos(angle), s = Math.Sin(angle);
        return [c * p[0] + s * p[1], -s * p[0] + c * p[1], p[2]];
    }

    private static double Distance(double[] a, double[] b)
    {
        double dx = a[0] - b[0], dy = a[1] - b[1], dz = a[2] - b[2];
        return Math.Sqrt(dx * dx + dy * dy + dz * dz);
    }

    private static double Norm(double[] a) => Math.Sqrt(a[0] * a[0] + a[1] * a[1] + a[2] * a[2]);

    private static (double[]? Dx, double[,]? Cov) LeastSquares(List<double[]> h, List<double> v, List<double> w)
    {
        var n = new double[4, 4];
        var y = new double[4];
        for (int k = 0; k < h.Count; k++)
        {
            for (int i = 0; i < 4; i++)
            {
                y[i] += h[k][i] * w[k] * v[k];
                for (int j = 0; j < 4; j++)
                    n[i, j] += h[k][i] * w[k] * h[k][j];
            }
        }
        var inv = Invert4(n);
        if (inv is null)
            return (null, null);
        var dx = new double[4];
        for (int i = 0; i < 4; i++)
            for (int j = 0; j < 4; j++)
                dx[i] += inv[i, j] * y[j];
        return (dx, inv);
    }

    private static double[,]? Invert4(double[,] a)
    {
        const int n = 4;
        var m = new double[n, 2 * n];
        for (int i = 0; i < n; i++)
        {
            for (int j = 0; j < n; j++) m[i, j] = a[i, j];
            m[i, n + i] = 1;
        }
        for (int col = 0; col < n; col++)
        {
            int pivot = col;
            for (int r = col + 1; r < n; r++)
                if (Math.Abs(m[r, col]) > Math.Abs(m[pivot, col])) pivot = r;
            if (Math.Abs(m[pivot, col]) < 1e-12)
                return null;
            if (pivot != col)
                for (int j = 0; j < 2 * n; j++) (m[col, j], m[pivot, j]) = (m[pivot, j], m[col, j]);
            double d = m[col, col];
            for (int j = 0; j < 2 * n; j++) m[col, j] /= d;
            for (int r = 0; r < n; r++)
            {
                if (r == col) continue;
                double f = m[r, col];
                for (int j = 0; j < 2 * n; j++) m[r, j] -= f * m[col, j];
            }
        }
        var inv = new double[n, n];
        for (int i = 0; i < n; i++)
            for (int j = 0; j < n; j++) inv[i, j] = m[i, n + j];
        return inv;
    }

    /// <summary>
    /// Geometric PDOP, HDOP and VDOP: unit weights, line-of-sight geometry only (the ESA/Navipedia definition),
    /// the same on every platform. The weighted least-squares covariance is a different quantity and is not used.
    /// </summary>
    private static (double Pdop, double Hdop, double Vdop) Dops(List<Sat> used, double[] x, double lat, double lon)
    {
        var h = used.Select(s =>
        {
            var p = RotateEarth(s.Pos, OmegaEarth * Distance(s.Pos, x) / SpeedOfLight);
            double rho = Distance(p, x);
            return new[] { (x[0] - p[0]) / rho, (x[1] - p[1]) / rho, (x[2] - p[2]) / rho, 1.0 };
        }).ToList();
        var (_, q) = LeastSquares(h, h.Select(_ => 0.0).ToList(), h.Select(_ => 1.0).ToList());
        if (q is null)
            return (0, 0, 0);
        // Rotate the position block of the cofactor matrix to East-North-Up
        var r = Geodesy.EnuRotation(lat, lon);
        var qe = new double[3, 3];
        for (int i = 0; i < 3; i++)
            for (int j = 0; j < 3; j++)
            {
                double s = 0;
                for (int k = 0; k < 3; k++)
                    for (int l = 0; l < 3; l++)
                        s += r[i, k] * q[k, l] * r[j, l];
                qe[i, j] = s;
            }
        double hdop = Math.Sqrt(Math.Max(0, qe[0, 0] + qe[1, 1]));
        double vdop = Math.Sqrt(Math.Max(0, qe[2, 2]));
        double pdop = Math.Sqrt(Math.Max(0, q[0, 0] + q[1, 1] + q[2, 2]));
        return (pdop, hdop, vdop);
    }
}

/// <summary>WGS-84 conversions (the Galileo Terrestrial Reference Frame agrees with WGS-84 at the centimetre level).</summary>
public static class Geodesy
{
    private const double A = 6_378_137.0;
    private const double F = 1 / 298.257223563;
    private const double E2 = F * (2 - F);

    public static double[] LlhToEcef(double latDeg, double lonDeg, double h)
    {
        double lat = latDeg * Math.PI / 180, lon = lonDeg * Math.PI / 180;
        double sinLat = Math.Sin(lat);
        double n = A / Math.Sqrt(1 - E2 * sinLat * sinLat);
        return
        [
            (n + h) * Math.Cos(lat) * Math.Cos(lon),
            (n + h) * Math.Cos(lat) * Math.Sin(lon),
            (n * (1 - E2) + h) * sinLat
        ];
    }

    /// <summary>Returns latitude and longitude in radians and ellipsoidal height in metres.</summary>
    public static (double, double, double) EcefToLlh(double[] x)
    {
        double p = Math.Sqrt(x[0] * x[0] + x[1] * x[1]);
        double lon = Math.Atan2(x[1], x[0]);
        double lat = Math.Atan2(x[2], p * (1 - E2));
        double h = 0;
        for (int i = 0; i < 10; i++)
        {
            double sinLat = Math.Sin(lat);
            double n = A / Math.Sqrt(1 - E2 * sinLat * sinLat);
            h = p / Math.Cos(lat) - n;
            lat = Math.Atan2(x[2], p * (1 - E2 * n / (n + h)));
        }
        return (lat, lon, h);
    }

    public static double[,] EnuRotation(double lat, double lon)
    {
        double sl = Math.Sin(lat), cl = Math.Cos(lat), so = Math.Sin(lon), co = Math.Cos(lon);
        return new double[,]
        {
            { -so, co, 0 },
            { -sl * co, -sl * so, cl },
            { cl * co, cl * so, sl }
        };
    }

    /// <summary>East-North-Up vector (m) from <paramref name="origin"/> to <paramref name="target"/>.</summary>
    public static double[] EcefToEnu(double[] origin, double[] target, double lat, double lon)
    {
        var r = EnuRotation(lat, lon);
        double dx = target[0] - origin[0], dy = target[1] - origin[1], dz = target[2] - origin[2];
        return
        [
            r[0, 0] * dx + r[0, 1] * dy + r[0, 2] * dz,
            r[1, 0] * dx + r[1, 1] * dy + r[1, 2] * dz,
            r[2, 0] * dx + r[2, 1] * dy + r[2, 2] * dz
        ];
    }

    public static double Elevation(double[] receiver, double[] satellite, double lat, double lon)
    {
        var enu = EcefToEnu(receiver, satellite, lat, lon);
        return Math.Atan2(enu[2], Math.Sqrt(enu[0] * enu[0] + enu[1] * enu[1]));
    }
}
