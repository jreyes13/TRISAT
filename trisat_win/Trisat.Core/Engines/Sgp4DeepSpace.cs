using System.Globalization;

namespace Trisat.Core.Engines;

/// <summary>
/// SGP4 for GNSS orbits: the deep-space branch (SDP4) of Vallado's "Revisiting Spacetrack Report #3" (2006), with WGS-72
/// constants, ported from satellite.js 5.0.0 (MIT licence, (c) 2013 Shashwat Kandadai and UCSC).
///
/// Every navigation satellite is far above the 225-minute limit of the near-Earth model, so only the deep-space model is
/// here: Sun and Moon, and the one-day resonance of geosynchronous BeiDou satellites. Element sets of other orbits (period
/// under 225 minutes, or eccentricity of 0.5 or more, where the half-day resonance applies) are refused, not approximated.
///
/// The same code exists in Swift (`Sgp4OrbitPropagator.swift`) and Kotlin (`Sgp4DeepSpace.kt`); `testdata/tle` checks the three.
/// </summary>
public sealed class Sgp4DeepSpace
{
    private const double TwoPi = 2 * Math.PI;
    private const double EarthRadius = 6378.135;
    private static readonly double Xke = 60 / Math.Sqrt(EarthRadius * EarthRadius * EarthRadius / 398600.8);
    private const double J2 = 0.001082616;
    private const double J3oj2 = -0.00000253881 / 0.001082616;
    private const double J4 = -0.00000165597;
    private const double X2o3 = 2.0 / 3.0;
    private const double EarthRate = 4.37526908801129966e-3; // rad/min

    /// <summary>Sun or Moon: long-period coefficients and secular rates (`dscom`, `dsinit`).</summary>
    private sealed class ThirdBody
    {
        private readonly double e2, e3, i2, i3, l2, l3, l4, gh2, gh3, gh4, h2, h3;
        private readonly double ze, zn, meanAnomaly;
        public readonly double dedt, didt, dmdt, dgh, dh;

        public ThirdBody(double cosG, double sinG, double cosI, double sinI, double cosH, double sinH, double strength,
            double ze, double zn, double meanAnomaly, double e, double inclination, double argPerigee, double meanMotion)
        {
            this.ze = ze;
            this.zn = zn;
            this.meanAnomaly = meanAnomaly;
            double sinim = Math.Sin(inclination);
            double cosim = Math.Cos(inclination);
            double sinomm = Math.Sin(argPerigee);
            double cosomm = Math.Cos(argPerigee);
            double emsq = e * e;
            double betasq = 1 - emsq;
            double a1 = cosG * cosH + sinG * cosI * sinH;
            double a3 = -sinG * cosH + cosG * cosI * sinH;
            double a7 = -cosG * sinH + sinG * cosI * cosH;
            double a8 = sinG * sinI;
            double a9 = sinG * sinH + cosG * cosI * cosH;
            double a10 = cosG * sinI;
            double a2 = cosim * a7 + sinim * a8;
            double a4 = cosim * a9 + sinim * a10;
            double a5 = -sinim * a7 + cosim * a8;
            double a6 = -sinim * a9 + cosim * a10;
            double x1 = a1 * cosomm + a2 * sinomm;
            double x2 = a3 * cosomm + a4 * sinomm;
            double x3 = -a1 * sinomm + a2 * cosomm;
            double x4 = -a3 * sinomm + a4 * cosomm;
            double x5 = a5 * sinomm;
            double x6 = a6 * sinomm;
            double x7 = a5 * cosomm;
            double x8 = a6 * cosomm;
            double z31 = 12 * x1 * x1 - 3 * x3 * x3;
            double z32 = 24 * x1 * x2 - 6 * x3 * x4;
            double z33 = 12 * x2 * x2 - 3 * x4 * x4;
            double z1 = 3 * (a1 * a1 + a2 * a2) + z31 * emsq;
            double z2 = 6 * (a1 * a3 + a2 * a4) + z32 * emsq;
            double z3 = 3 * (a3 * a3 + a4 * a4) + z33 * emsq;
            double z11 = -6 * a1 * a5 + emsq * (-24 * x1 * x7 - 6 * x3 * x5);
            double z12a = -6 * (a1 * a6 + a3 * a5);
            double z12 = z12a + emsq * (-24 * (x2 * x7 + x1 * x8) - 6 * (x3 * x6 + x4 * x5));
            double z13 = -6 * a3 * a6 + emsq * (-24 * x2 * x8 - 6 * x4 * x6);
            double z21 = 6 * a2 * a5 + emsq * (24 * x1 * x5 - 6 * x3 * x7);
            double z22a = 6 * (a4 * a5 + a2 * a6);
            double z22 = z22a + emsq * (24 * (x2 * x5 + x1 * x6) - 6 * (x4 * x7 + x3 * x8));
            double z23 = 6 * a4 * a6 + emsq * (24 * x2 * x6 - 6 * x4 * x8);
            z1 = z1 + z1 + betasq * z31;
            z2 = z2 + z2 + betasq * z32;
            z3 = z3 + z3 + betasq * z33;
            double s3 = strength / meanMotion;
            double s2 = -0.5 * s3 / betasq.SquareRoot();
            double s4 = s3 * betasq.SquareRoot();
            double s1 = -15 * e * s4;
            double s5 = x1 * x3 + x2 * x4;
            double s6 = x2 * x3 + x1 * x4;
            double s7 = x2 * x4 - x1 * x3;

            e2 = 2 * s1 * s6;
            e3 = 2 * s1 * s7;
            i2 = 2 * s2 * z12;
            i3 = 2 * s2 * (z13 - z11);
            l2 = -2 * s3 * z2;
            l3 = -2 * s3 * (z3 - z1);
            l4 = -2 * s3 * (-21 - 9 * emsq) * ze;
            gh2 = 2 * s4 * z32;
            gh3 = 2 * s4 * (z33 - z31);
            gh4 = -18 * s4 * ze;
            h2 = -2 * s2 * z22;
            h3 = -2 * s2 * (z23 - z21);
            dedt = s1 * zn * s5;
            didt = s2 * zn * (z11 + z13);
            dmdt = -zn * s3 * (z1 + z3 - 14 - 6 * emsq);
            dgh = s4 * zn * (z31 + z33 - 6);
            // The node rate has no meaning within 3 degrees of the equator
            bool nearEquator = inclination < 5.2359877e-2 || inclination > Math.PI - 5.2359877e-2;
            dh = nearEquator ? 0 : -zn * s2 * (z21 + z23) / sinim;
        }

        /// <summary>Long-period changes at <paramref name="t"/> minutes.</summary>
        public (double E, double I, double L, double Gh, double H) Periodics(double t)
        {
            double zm = meanAnomaly + zn * t;
            double zf = zm + 2 * ze * Math.Sin(zm);
            double sinzf = Math.Sin(zf);
            double f2 = 0.5 * sinzf * sinzf - 0.25;
            double f3 = -0.5 * sinzf * Math.Cos(zf);
            return (e2 * f2 + e3 * f3, i2 * f2 + i3 * f3, l2 * f2 + l3 * f3 + l4 * sinzf,
                gh2 * f2 + gh3 * f3 + gh4 * sinzf, h2 * f2 + h3 * f3);
        }
    }

    /// <summary>One-day resonance of geosynchronous orbits.</summary>
    private sealed record Resonance(double Del1, double Del2, double Del3, double Xlamo, double Xfact);

    private readonly double bstar, e0, i0, node0, argp0, m0, n0, mdot, argpdot, nodedot, nodecf, cc1, cc4, t2cof, gsto, dedt, didt, dmdt, dnodt, domdt;
    private readonly ThirdBody sun, moon;
    private readonly Resonance? resonance;

    public DateTimeOffset Epoch { get; }
    public int CatalogNumber { get; }

    private Sgp4DeepSpace(int catalogNumber, DateTimeOffset epoch, double bstar, double i, double node, double ecc,
        double w, double m, double n, double ao)
    {
        CatalogNumber = catalogNumber;
        Epoch = epoch;
        this.bstar = bstar;
        e0 = ecc;
        i0 = i;
        node0 = node;
        argp0 = w;
        m0 = m;
        n0 = n;
        double eccsq = ecc * ecc;
        double omeosq = 1 - eccsq;
        double rteosq = Math.Sqrt(omeosq);
        double cosio = Math.Cos(i);
        double sinio = Math.Sin(i);
        double cosio2 = cosio * cosio;
        double cosio4 = cosio2 * cosio2;

        // Secular rates and drag (`sgp4init`)
        double con41 = 3 * cosio2 - 1;
        double con42 = 1 - 5 * cosio2;
        double x1mth2 = 1 - cosio2;
        double po = ao * omeosq;
        double pinvsq = 1 / (po * po);
        double q = (120.0 - 78.0) / EarthRadius;
        double tsi = 1 / (ao - (78 / EarthRadius + 1));
        double eta = ao * ecc * tsi;
        double etasq = eta * eta;
        double eeta = ecc * eta;
        double psisq = Math.Abs(1 - etasq);
        double coef = q * q * q * q * Math.Pow(tsi, 4);
        double coef1 = coef / Math.Pow(psisq, 3.5);
        double cc2a = ao * (1 + 1.5 * etasq + eeta * (4 + etasq));
        double cc2b = 0.375 * J2 * tsi / psisq * con41 * (8 + 3 * etasq * (8 + etasq));
        cc1 = bstar * coef1 * n * (cc2a + cc2b);
        double cc4a = eta * (2 + 0.5 * etasq) + ecc * (0.5 + 2 * etasq);
        double cc4b = -3 * con41 * (1 - 2 * eeta + etasq * (1.5 - 0.5 * eeta));
        double cc4c = 0.75 * x1mth2 * (2 * etasq - eeta * (1 + etasq)) * Math.Cos(2 * w);
        cc4 = 2 * n * coef1 * ao * omeosq * (cc4a - J2 * tsi / (ao * psisq) * (cc4b + cc4c));
        t2cof = 1.5 * cc1;
        double temp1 = 1.5 * J2 * pinvsq * n;
        double temp2 = 0.5 * temp1 * J2 * pinvsq;
        double temp3 = -0.46875 * J4 * pinvsq * pinvsq * n;
        mdot = n + 0.5 * temp1 * rteosq * con41 + 0.0625 * temp2 * rteosq * (13 - 78 * cosio2 + 137 * cosio4);
        double argpdotA = -0.5 * temp1 * con42 + 0.0625 * temp2 * (7 - 114 * cosio2 + 395 * cosio4);
        argpdot = argpdotA + temp3 * (3 - 36 * cosio2 + 49 * cosio4);
        double xhdot1 = -temp1 * cosio;
        nodedot = xhdot1 + (0.5 * temp2 * (4 - 19 * cosio2) + 2 * temp3 * (3 - 7 * cosio2)) * cosio;
        nodecf = 3.5 * omeosq * xhdot1 * cc1;
        gsto = SiderealTime(epoch);

        // Sun and Moon at the epoch (`dscom`)
        double days = UnixDays(epoch) + 25567.5; // from 1900 January 0.5
        double cnod = Math.Cos(node);
        double snod = Math.Sin(node);
        double xnodce = (4.5236020 - 9.2422029e-4 * days) % TwoPi;
        double stem = Math.Sin(xnodce);
        double ctem = Math.Cos(xnodce);
        double zcosil = 0.91375164 - 0.03568096 * ctem;
        double zsinil = (1 - zcosil * zcosil).SquareRoot();
        double zsinhl = 0.089683511 * stem / zsinil;
        double zcoshl = (1 - zsinhl * zsinhl).SquareRoot();
        double gam = 5.8351514 + 0.0019443680 * days;
        double zx = Math.Atan2(0.39785416 * stem / zsinil, zcoshl * ctem + 0.91744867 * zsinhl * stem) + gam - xnodce;
        sun = new ThirdBody(0.1945905, -0.98088458, 0.91744867, 0.39785416, cnod, snod, 2.9864797e-6, 0.01675, 1.19459e-5,
            (6.2565837 + 0.017201977 * days) % TwoPi, ecc, i, w, n);
        moon = new ThirdBody(Math.Cos(zx), Math.Sin(zx), zcosil, zsinil, zcoshl * cnod + zsinhl * snod,
            snod * zcoshl - cnod * zsinhl, 4.7968065e-7, 0.05490, 1.5835218e-4,
            (4.7199672 + (0.22997150 * days - gam)) % TwoPi, ecc, i, w, n);
        dedt = sun.dedt + moon.dedt;
        didt = sun.didt + moon.didt;
        dmdt = sun.dmdt + moon.dmdt;
        dnodt = sun.dh + moon.dh;
        domdt = sun.dgh - cosio * sun.dh + moon.dgh - cosio * moon.dh;

        // One-day resonance (`dsinit`)
        if (n > 0.0034906585 && n < 0.0052359877)
        {
            double aonv = Math.Pow(n / Xke, X2o3);
            double c1 = 1 + cosio;
            double g200 = 1 + eccsq * (-2.5 + 0.8125 * eccsq);
            double g310 = 1 + 2 * eccsq;
            double g300 = 1 + eccsq * (-6 + 6.60937 * eccsq);
            double f220 = 0.75 * c1 * c1;
            double f311 = 0.9375 * sinio * sinio * (1 + 3 * cosio) - 0.75 * c1;
            double f330 = 1.875 * c1 * c1 * c1;
            double scale = 3 * n * n * aonv * aonv;
            resonance = new Resonance(scale * f311 * g310 * 2.1460748e-6 * aonv, 2 * scale * f220 * g200 * 1.7891679e-6,
                3 * scale * f330 * g300 * 2.2123015e-7 * aonv, (m + node + w - gsto) % TwoPi,
                mdot + argpdot + nodedot + dmdt + domdt + dnodt - (n + EarthRate));
        }
    }

    /// <summary>Null when the two lines are damaged or describe another kind of orbit.</summary>
    public static Sgp4DeepSpace? Parse(string line1, string line2)
    {
        if (!ChecksumIsValid(line1) || !ChecksumIsValid(line2) || line1[0] != '1' || line2[0] != '2'
            || line1.Substring(2, 5) != line2.Substring(2, 5))
            return null;
        static bool Number(string s, out double v) => double.TryParse(s.Trim(), NumberStyles.Float, CultureInfo.InvariantCulture, out v);
        if (!Number(line1.Substring(2, 5), out var catalog) || !Number(line1.Substring(18, 2), out var yy)
            || !Number(line1.Substring(20, 12), out var day) || !Number(line1.Substring(54, 5), out var mantissa)
            || !Number(line1.Substring(59, 2), out var exponent) || !Number(line2.Substring(8, 8), out var inc)
            || !Number(line2.Substring(17, 8), out var raan) || !Number("0." + line2.Substring(26, 7).Trim(), out var ecc)
            || !Number(line2.Substring(34, 8), out var argp) || !Number(line2.Substring(43, 8), out var ma)
            || !Number(line2.Substring(52, 11), out var revs) || revs <= 0 || ecc >= 0.5 || day < 1 || day >= 367)
            return null;
        const double rad = Math.PI / 180;
        double i = inc * rad;
        int year = (int)yy + (yy < 57 ? 2000 : 1900);
        var epoch = new DateTimeOffset(year, 1, 1, 0, 0, 0, TimeSpan.Zero).AddTicks((long)Math.Round((day - 1) * TimeSpan.TicksPerDay));
        double bstar = (line1[53] == '-' ? -1 : 1) * mantissa * 1e-5 * Math.Pow(10, exponent);

        // Mean motion of the Brouwer model from the Kozai one in the element set (`initl`)
        double kozai = revs * TwoPi / 1440;
        double eccsq = ecc * ecc;
        double omeosq = 1 - eccsq;
        double rteosq = omeosq.SquareRoot();
        double cosio = Math.Cos(i);
        double cosio2 = cosio * cosio;
        double ak = Math.Pow(Xke / kozai, X2o3);
        double d1 = 0.75 * J2 * (3 * cosio2 - 1) / (rteosq * omeosq);
        double del = d1 / (ak * ak);
        double adel = ak * (1 - del * del - del * (1.0 / 3.0 + 134 * del * del / 81));
        del = d1 / (adel * adel);
        double n = kozai / (1 + del);
        double ao = Math.Pow(Xke / n, X2o3);
        if (TwoPi / n < 225 || ao * (1 - ecc) <= 1 + 220 / EarthRadius)
            return null;
        return new Sgp4DeepSpace((int)catalog, epoch, bstar, i, raan * rad, ecc, argp * rad, ma * rad, n, ao);
    }

    /// <summary>Position in kilometres in TEME (true equator, mean equinox), or null when the elements no longer describe an orbit.</summary>
    public (double X, double Y, double Z)? Position(DateTimeOffset utc)
    {
        double t = (utc - Epoch).TotalMinutes;
        double t2 = t * t;

        // Secular changes, then those of the Sun, the Moon and the resonance (`dspace`)
        double mm = m0 + mdot * t + dmdt * t;
        double argpm = argp0 + argpdot * t + domdt * t;
        double nodem = node0 + nodedot * t + nodecf * t2 + dnodt * t;
        double em = e0 + dedt * t;
        double inclm = i0 + didt * t;
        double nm = n0;
        if (resonance is { } daily)
        {
            double step = t > 0 ? 720.0 : -720.0;
            double atime = 0.0;
            double xni = n0;
            double xli = daily.Xlamo;
            while (true)
            {
                double p1 = xli - 0.13130908;
                double p2 = 2 * (xli - 2.8843198);
                double p3 = 3 * (xli - 0.37448087);
                double ldot = xni + daily.Xfact;
                double ndot = daily.Del1 * Math.Sin(p1) + daily.Del2 * Math.Sin(p2) + daily.Del3 * Math.Sin(p3);
                double nddot = (daily.Del1 * Math.Cos(p1) + 2 * daily.Del2 * Math.Cos(p2) + 3 * daily.Del3 * Math.Cos(p3)) * ldot;
                if (Math.Abs(t - atime) >= 720)
                {
                    xli += ldot * step + ndot * 259200;
                    xni += ndot * step + nddot * 259200;
                    atime += step;
                    continue;
                }
                double ft = t - atime;
                nm = xni + ndot * ft + nddot * ft * ft * 0.5;
                double longitude = xli + ldot * ft + ndot * ft * ft * 0.5;
                mm = longitude - nodem - argpm + (gsto + t * EarthRate) % TwoPi;
                break;
            }
        }
        if (nm <= 0)
            return null;
        double tempa = 1 - cc1 * t;
        double am = Math.Pow(Xke / nm, X2o3) * tempa * tempa;
        em -= bstar * cc4 * t;
        if (em >= 1 || em < -0.001)
            return null;
        em = Math.Max(em, 1e-6);
        mm += n0 * t2cof * t2;
        double xlm = (mm + argpm + nodem) % TwoPi;
        nodem %= TwoPi;
        argpm %= TwoPi;
        mm = (xlm - argpm - nodem) % TwoPi;

        // Long-period changes (`dpper`)
        var s = sun.Periodics(t);
        var l = moon.Periodics(t);
        double pinc = s.I + l.I;
        double pl = s.L + l.L;
        double pgh = s.Gh + l.Gh;
        double ph = s.H + l.H;
        double ep = em + s.E + l.E;
        double xincp = inclm + pinc;
        double nodep = nodem;
        double argpp = argpm;
        double mp = mm;
        double sinip = Math.Sin(xincp);
        double cosip = Math.Cos(xincp);
        if (xincp >= 0.2)
        {
            ph /= sinip;
            pgh -= cosip * ph;
            argpp += pgh;
            nodep += ph;
            mp += pl;
        }
        else
        {
            // Lyddane's form near the equator
            double sinop = Math.Sin(nodep);
            double cosop = Math.Cos(nodep);
            double alfdp = sinip * sinop + ph * cosop + pinc * cosip * sinop;
            double betdp = sinip * cosop - ph * sinop + pinc * cosip * cosop;
            nodep %= TwoPi;
            double xls = mp + argpp + cosip * nodep + pl + pgh - pinc * nodep * sinip;
            double before = nodep;
            nodep = Math.Atan2(alfdp, betdp);
            if (Math.Abs(before - nodep) > Math.PI)
                nodep += nodep < before ? TwoPi : -TwoPi;
            mp += pl;
            argpp = xls - mp - cosip * nodep;
        }
        if (xincp < 0)
        {
            xincp = -xincp;
            nodep += Math.PI;
            argpp -= Math.PI;
        }
        if (ep < 0 || ep > 1)
            return null;
        ep = Math.Min(ep, 0.999999);
        sinip = Math.Sin(xincp);
        cosip = Math.Cos(xincp);
        double onePlusCos = Math.Abs(cosip + 1) > 1.5e-12 ? 1 + cosip : 1.5e-12;
        double aycof = -0.5 * J3oj2 * sinip;
        double xlcof = -0.25 * J3oj2 * sinip * (3 + 5 * cosip) / onePlusCos;

        // Kepler's equation
        double axnl = ep * Math.Cos(argpp);
        double k = 1 / (am * (1 - ep * ep));
        double aynl = ep * Math.Sin(argpp) + k * aycof;
        double xl = mp + argpp + nodep + k * xlcof * axnl;
        double u = Wrap(xl - nodep);
        double eo1 = u;
        double sineo1 = 0.0;
        double coseo1 = 0.0;
        for (int iteration = 0; iteration < 10; iteration++)
        {
            sineo1 = Math.Sin(eo1);
            coseo1 = Math.Cos(eo1);
            double step = (u - aynl * coseo1 + axnl * sineo1 - eo1) / (1 - coseo1 * axnl - sineo1 * aynl);
            eo1 += Math.Clamp(step, -0.95, 0.95);
            if (Math.Abs(step) < 1e-12)
                break;
        }

        // Short-period changes and orientation
        double ecose = axnl * coseo1 + aynl * sineo1;
        double esine = axnl * sineo1 - aynl * coseo1;
        double el2 = axnl * axnl + aynl * aynl;
        double p = am * (1 - el2);
        if (p <= 0)
            return null;
        double rl = am * (1 - ecose);
        double betal = (1 - el2).SquareRoot();
        double g = esine / (1 + betal);
        double sinu = am / rl * (sineo1 - aynl - axnl * g);
        double cosu = am / rl * (coseo1 - axnl + aynl * g);
        double sin2u = 2 * cosu * sinu;
        double cos2u = 1 - 2 * sinu * sinu;
        double c1 = 0.5 * J2 / p;
        double c2 = c1 / p;
        double cosisq = cosip * cosip;
        double mrt = rl * (1 - 1.5 * c2 * betal * (3 * cosisq - 1)) + 0.5 * c1 * (1 - cosisq) * cos2u;
        if (mrt < 1)
            return null;
        double su = Math.Atan2(sinu, cosu) - 0.25 * c2 * (7 * cosisq - 1) * sin2u;
        double xnode = nodep + 1.5 * c2 * cosip * sin2u;
        double xinc = xincp + 1.5 * c2 * cosip * sinip * cos2u;
        double r = mrt * EarthRadius;
        return (r * (Math.Cos(xnode) * Math.Cos(su) - Math.Sin(xnode) * Math.Cos(xinc) * Math.Sin(su)),
            r * (Math.Sin(xnode) * Math.Cos(su) + Math.Cos(xnode) * Math.Cos(xinc) * Math.Sin(su)),
            r * Math.Sin(xinc) * Math.Sin(su));
    }

    /// <summary>Azimuth (from true north, clockwise) and elevation in degrees, seen from a point on the WGS-84 ellipsoid.</summary>
    public (double Azimuth, double Elevation)? LookAngles(DateTimeOffset utc, double latitude, double longitude, double heightM = 0)
    {
        if (Position(utc) is not { } teme)
            return null;
        double g = SiderealTime(utc);
        const double rad = Math.PI / 180;
        double x = teme.X * Math.Cos(g) + teme.Y * Math.Sin(g);
        double y = -teme.X * Math.Sin(g) + teme.Y * Math.Cos(g);
        double sinLat = Math.Sin(latitude * rad);
        double cosLat = Math.Cos(latitude * rad);
        double sinLon = Math.Sin(longitude * rad);
        double cosLon = Math.Cos(longitude * rad);
        double e2 = 0.00669437999014;
        double normal = 6378.137 / (1 - e2 * sinLat * sinLat).SquareRoot();
        double h = heightM / 1000;
        double dx = x - (normal + h) * cosLat * cosLon;
        double dy = y - (normal + h) * cosLat * sinLon;
        double dz = teme.Z - (normal * (1 - e2) + h) * sinLat;
        double east = -sinLon * dx + cosLon * dy;
        double north = -sinLat * cosLon * dx - sinLat * sinLon * dy + cosLat * dz;
        double up = cosLat * cosLon * dx + cosLat * sinLon * dy + sinLat * dz;
        double azimuth = Math.Atan2(east, north) / rad;
        return (azimuth < 0 ? azimuth + 360 : azimuth, Math.Atan2(up, Math.Sqrt(east * east + north * north)) / rad);
    }

    /// <summary>Greenwich mean sidereal time in radians (IAU 1982, UTC taken as UT1).</summary>
    public static double SiderealTime(DateTimeOffset utc)
    {
        double c = (UnixDays(utc) - 10957.5) / 36525; // from J2000
        double seconds = -6.2e-6 * c * c * c + 0.093104 * c * c + (876600.0 * 3600 + 8640184.812866) * c + 67310.54841;
        double g = seconds * Math.PI / 43200 % TwoPi;
        return g < 0 ? g + TwoPi : g;
    }

    private static double UnixDays(DateTimeOffset utc) => (utc - DateTimeOffset.UnixEpoch).TotalDays;

    private static double Wrap(double v) => v % TwoPi;

    /// <summary>Column 69: sum of the digits, with 1 for every minus sign, modulo 10.</summary>
    private static bool ChecksumIsValid(string line)
    {
        if (line.Length != 69 || line.Any(ch => ch is < ' ' or > '~'))
            return false;
        int sum = line.Take(68).Sum(ch => ch is >= '0' and <= '9' ? ch - '0' : ch == '-' ? 1 : 0);
        return sum % 10 == line[68] - '0';
    }
}

file static class DoubleExtensions
{
    public static double SquareRoot(this double value) => Math.Sqrt(value);
}
