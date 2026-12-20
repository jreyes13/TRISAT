using System;
using Trisat.Core.Models;

namespace Trisat.Core.Parsers;

/// <summary>
/// Decodes Galileo I/NAV ephemeris, clock and health from the 128-bit data of words 1..5
/// (Galileo OS SIS ICD v2.1, Section 4.3.5). Bit 0 of each word is the MSB of its 6-bit word type.
/// </summary>
public static class GalileoEphemerisDecoder
{
    private const double Pi = 3.1415926535898; // value prescribed by the Galileo OS SIS ICD

    /// <summary>
    /// Returns the ephemeris, or null when a word is missing/has the wrong type or the IODnav of words 1..4 differ
    /// (a mixed set would describe no real orbit).
    /// </summary>
    public static GalileoEphemeris? TryDecode(int svid, byte[]? wt1, byte[]? wt2, byte[]? wt3, byte[]? wt4, byte[]? wt5)
    {
        if (!IsWord(wt1, 1) || !IsWord(wt2, 2) || !IsWord(wt3, 3) || !IsWord(wt4, 4) || !IsWord(wt5, 5))
            return null;

        int iod1 = (int)U(wt1!, 6, 10);
        if ((int)U(wt2!, 6, 10) != iod1 || (int)U(wt3!, 6, 10) != iod1 || (int)U(wt4!, 6, 10) != iod1)
            return null;

        // Word 1: IODnav(10) toe(14) M0(32) e(32) sqrtA(32)
        double toe = U(wt1!, 16, 14) * 60.0;
        double m0 = S(wt1!, 30, 32) * Math.Pow(2, -31) * Pi;
        double e = U(wt1!, 62, 32) * Math.Pow(2, -33);
        double sqrtA = U(wt1!, 94, 32) * Math.Pow(2, -19);

        // Word 2: IODnav(10) OMEGA0(32) i0(32) omega(32) IDOT(14)
        double omega0 = S(wt2!, 16, 32) * Math.Pow(2, -31) * Pi;
        double i0 = S(wt2!, 48, 32) * Math.Pow(2, -31) * Pi;
        double omega = S(wt2!, 80, 32) * Math.Pow(2, -31) * Pi;
        double idot = S(wt2!, 112, 14) * Math.Pow(2, -43) * Pi;

        // Word 3: IODnav(10) OMEGADOT(24) dn(16) Cuc(16) Cus(16) Crc(16) Crs(16) SISA(8)
        double omegaDot = S(wt3!, 16, 24) * Math.Pow(2, -43) * Pi;
        double deltaN = S(wt3!, 40, 16) * Math.Pow(2, -43) * Pi;
        double cuc = S(wt3!, 56, 16) * Math.Pow(2, -29);
        double cus = S(wt3!, 72, 16) * Math.Pow(2, -29);
        double crc = S(wt3!, 88, 16) * Math.Pow(2, -5);
        double crs = S(wt3!, 104, 16) * Math.Pow(2, -5);
        int sisa = (int)U(wt3!, 120, 8);

        // Word 4: IODnav(10) SVID(6) Cic(16) Cis(16) toc(14) af0(31) af1(21) af2(6)
        int wordSvid = (int)U(wt4!, 16, 6);
        if (wordSvid != 0 && wordSvid != svid)
            return null;
        double cic = S(wt4!, 22, 16) * Math.Pow(2, -29);
        double cis = S(wt4!, 38, 16) * Math.Pow(2, -29);
        double toc = U(wt4!, 54, 14) * 60.0;
        double af0 = S(wt4!, 68, 31) * Math.Pow(2, -34);
        double af1 = S(wt4!, 99, 21) * Math.Pow(2, -46);
        double af2 = S(wt4!, 120, 6) * Math.Pow(2, -59);

        // Word 5: ai0(11) ai1(11) ai2(14) region flags(5) BGD E1/E5a(10) BGD E1/E5b(10) E5bHS(2) E1bHS(2) E5bDVS(1) E1bDVS(1)
        double bgdE5a = S(wt5!, 47, 10) * Math.Pow(2, -32);
        double bgdE5b = S(wt5!, 57, 10) * Math.Pow(2, -32);
        int e5bHs = (int)U(wt5!, 67, 2);
        int e1bHs = (int)U(wt5!, 69, 2);
        bool e5bDvsOk = U(wt5!, 71, 1) == 0; // 0 = navigation data valid
        bool e1bDvsOk = U(wt5!, 72, 1) == 0;

        return new GalileoEphemeris(
            svid, iod1, toe, m0, e, sqrtA, omega0, i0, omega, idot, omegaDot, deltaN,
            cuc, cus, crc, crs, cic, cis, toc, af0, af1, af2, sisa, bgdE5a, bgdE5b,
            e1bHs, e5bHs, e1bDvsOk, e5bDvsOk);
    }

    private static bool IsWord(byte[]? data, int type) => data is { Length: >= 16 } && U(data, 0, 6) == (ulong)type;

    private static ulong U(byte[] data, int offset, int len) => GalileoINavParser.ReadBits(data, offset, len);

    private static long S(byte[] data, int offset, int len)
    {
        ulong raw = GalileoINavParser.ReadBits(data, offset, len);
        long value = (long)raw;
        if ((raw & (1UL << (len - 1))) != 0)
            value -= 1L << len;
        return value;
    }
}
