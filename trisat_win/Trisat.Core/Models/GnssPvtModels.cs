using System;
using System.Collections.Generic;
using System.Linq;

namespace Trisat.Core.Models;

/// <summary>One UBX-RXM-RAWX measurement (pseudorange in metres, carrier phase in cycles, Doppler in Hz).</summary>
public sealed record RawxMeasurement(
    int GnssId,
    int SvId,
    int SigId,
    double PseudorangeM,
    double CarrierPhaseCycles,
    float DopplerHz,
    int CnoDbHz,
    double PseudorangeStdevM,
    bool PseudorangeValid);

/// <summary>
/// One UBX-RXM-RAWX epoch. <see cref="RcvTowSeconds"/> and <see cref="Week"/> are receiver time in the GPS time scale
/// (GST shares the GPS second; GST week = GPS week - 1024).
/// </summary>
public sealed record RawxEpoch(
    double RcvTowSeconds,
    int Week,
    int LeapSeconds,
    bool LeapSecondsKnown,
    IReadOnlyList<RawxMeasurement> Measurements,
    DateTimeOffset ReceivedUtc);

/// <summary>
/// Galileo I/NAV broadcast ephemeris and clock (OS SIS ICD v2.1 words 1..5), decoded from OSNMA-authenticated words.
/// Angles in radians, times in GST seconds of week.
/// </summary>
public sealed record GalileoEphemeris(
    int Svid,
    int IodNav,
    double Toe,
    double M0,
    double Eccentricity,
    double SqrtA,
    double Omega0,
    double I0,
    double Omega,
    double Idot,
    double OmegaDot,
    double DeltaN,
    double Cuc,
    double Cus,
    double Crc,
    double Crs,
    double Cic,
    double Cis,
    double Toc,
    double Af0,
    double Af1,
    double Af2,
    int SisaIndex,
    double BgdE1E5aSeconds,
    double BgdE1E5bSeconds,
    int E1bHealth,
    int E5bHealth,
    bool E1bDataValid,
    bool E5bDataValid)
{
    public bool IsHealthy => E1bHealth == 0 && E5bHealth == 0 && E1bDataValid && E5bDataValid;
}

/// <summary>
/// Ephemeris whose words 1..5 were covered by a verified OSNMA ADKD=0 tag (authenticated with a TESLA key that chains
/// to a DSM-KROOT signed by the local EUSPA public key).
/// </summary>
public sealed record AuthenticatedEphemeris(
    GalileoEphemeris Ephemeris,
    long AuthenticatedSubframeGst,
    DateTimeOffset AuthenticatedUtc);

/// <summary>Chi-square consistency of the pseudorange residuals (needs at least five satellites).</summary>
public enum PvtConsistency
{
    NotTestable,
    Passed,
    Failed,
    /// <summary>The residual check passed, but a different set of satellites also passes it with a position far away.</summary>
    Ambiguous
}

public enum AuthenticatedPvtMode
{
    DualFrequencyIonoFree,
    SingleFrequencyE1NoIono
}

/// <summary>
/// Galileo-only position computed exclusively from OSNMA-authenticated navigation data.
/// The pseudoranges themselves are receiver measurements: OSNMA authenticates the navigation message, not the ranges.
/// </summary>
public sealed record AuthenticatedPositionFix(
    DateTimeOffset ReceivedUtc,
    GstTime Gst,
    double LatitudeDeg,
    double LongitudeDeg,
    double HeightM,
    double ReceiverClockBiasM,
    IReadOnlyList<int> UsedSvids,
    AuthenticatedPvtMode Mode,
    double Pdop,
    double Hdop,
    double Vdop,
    double ResidualRmsM,
    double? HorizontalOffsetToReceiverM,
    double? VerticalOffsetToReceiverM,
    IReadOnlyList<int> ExcludedSvids,
    PvtConsistency Consistency,
    // Satellites the residual test removed as faulty (a subset of ExcludedSvids)
    IReadOnlyList<int>? FaultExcludedSvids = null,
    // Largest distance to another solution that leaves out as many satellites and also passes the residual test
    double? AlternativeSeparationM = null,
    // C/N0 floor the solver applied to this fix (audit F11)
    int MinCnoDbHz = 0,
    // Used satellites whose E1 (or, iono-free, E5b) signal was below the strong-signal floor
    IReadOnlyList<int>? WeakSvids = null)
{
    public int SatelliteCount => UsedSvids.Count;

    /// <summary>Authenticated navigation data, but weak signals were used: the position can be tens of metres off.</summary>
    public bool Approximate => WeakSvids is { Count: > 0 };

    /// <summary>
    /// C/N0 floor and weak satellites for the session log, so the server classifies the fix from what was used,
    /// not from the option selected (audit F11). Same text on Android and iOS.
    /// </summary>
    public string CnoText =>
        (MinCnoDbHz > 0 ? $" · min C/N0 {MinCnoDbHz} dB-Hz" : string.Empty) +
        (Approximate ? " · weak signals used: " + string.Join(",", WeakSvids!.OrderBy(v => v).Select(v => $"E{v:D2}")) : string.Empty) +
        (Approximate ? " · approximate (weak signals)" : string.Empty);

    public string ConsistencyLabel => Consistency switch
    {
        PvtConsistency.Passed => "residual check passed",
        PvtConsistency.Failed => "residual check FAILED",
        PvtConsistency.Ambiguous => "residual check AMBIGUOUS",
        _ => "no redundancy to check residuals"
    };

    public string ModeLabel => Mode == AuthenticatedPvtMode.DualFrequencyIonoFree
        ? "E1+E5b iono-free"
        : "E1 single-frequency, no iono model";
}
