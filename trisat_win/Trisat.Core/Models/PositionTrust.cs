using System;

namespace Trisat.Core.Models;

public enum PositionTrustLevel
{
    NotAuthenticated,
    Authenticated,
    Caution,
    Alert
}

/// <summary>
/// Answers one question on every tab: is there an OSNMA-authenticated position right now?
/// Independent of the threat score, which rates signals and navigation data, not the position.
/// Same rule and texts on Android (PositionTrust.kt) and iOS/macOS (PositionTrust.swift).
/// "Authenticated" means computed only from OSNMA-authenticated navigation data: pseudoranges are never
/// cryptographically protected.
/// </summary>
public sealed record PositionTrust(PositionTrustLevel Level, string Title, string Detail)
{
    public const double MaxAgeSeconds = 10;
    public const int MinSatellites = 4;
    public const double MaxPdop = 10;
    private const string NotAuthenticatedTitle = "POSITION NOT AUTHENTICATED";
    private const string AuthenticatedTitle = "OSNMA-AUTHENTICATED POSITION";
    public const string NoRedundancy = "No redundancy check (4 satellites)";
    public const string CrossChecked = "Ranges cross-checked";
    /// <summary>Audit F05: one satellite to spare; in the lab sweep a 100 m error in one range passed the test.</summary>
    public const string LimitedCheck = "Limited range check (5 satellites): an error of 100 m can go unnoticed";

    /// <summary>What the residual test of a green fix is worth, by the satellites it used.</summary>
    public static string RedundancyText(AuthenticatedPositionFix fix) =>
        fix.Consistency == PvtConsistency.NotTestable ? NoRedundancy :
        fix.SatelliteCount <= MinSatellites + 1 ? LimitedCheck : CrossChecked;

    /// <summary>
    /// True when this fix, while fresh, is green: the first such fix is the session's first authenticated
    /// position. A fix that is computed but amber does not count (audit F12).
    /// </summary>
    public static bool IsAdmissible(AuthenticatedPositionFix fix) =>
        fix.Consistency is not (PvtConsistency.Failed or PvtConsistency.Ambiguous) && !fix.Approximate && fix.Pdop <= MaxPdop;

    /// <summary>
    /// PDOP for the session log: rounded up to hundredths, so the logged value passes PDOP &lt;= 10 exactly when
    /// the fix did (audit F09). Plain rounding would log 10.004 as 10.00 and let the server call it green.
    /// </summary>
    public static string LogPdop(double pdop) =>
        (Math.Ceiling(pdop * 100) / 100).ToString("F2", System.Globalization.CultureInfo.InvariantCulture);

    public static string AmbiguityText(AuthenticatedPositionFix fix) => fix.AlternativeSeparationM is { } d
        ? FormattableString.Invariant($"Another set of satellites also fits, {d:F0} m away")
        : "Too many satellites removed to tell which one was wrong";

    /// <param name="noFixReason">Why the last pseudorange epoch gave no authenticated position; null before the first epoch.</param>
    /// <param name="unavailableReason">Why this source can never give an authenticated position (simulation, device location).</param>
    public static PositionTrust Evaluate(OsnmaLiveSummary summary, AuthenticatedPositionFix? fix, bool hadFix,
        string? noFixReason, string? unavailableReason, DateTimeOffset nowUtc)
    {
        if (unavailableReason is not null)
            return new(PositionTrustLevel.NotAuthenticated, NotAuthenticatedTitle, unavailableReason);
        if (summary.FailedTags > 0)
            return new(PositionTrustLevel.Alert, "OSNMA CHECK FAILED",
                $"{summary.FailedTags} tag(s) did not match the navigation data: do not trust the position");

        double age = fix is null ? double.MaxValue : Math.Max(0, (nowUtc - fix.ReceivedUtc).TotalSeconds);
        if (fix is not null && age <= MaxAgeSeconds)
        {
            string offset = fix.HorizontalOffsetToReceiverM is { } h
                ? FormattableString.Invariant($" · {h:F1} m from the receiver position")
                : string.Empty;
            string detail = $"{fix.SatelliteCount} authenticated satellites · {(int)age} s ago{offset}";
            if (fix.Consistency == PvtConsistency.Failed)
                return new(PositionTrustLevel.Caution, NotAuthenticatedTitle, $"The satellite ranges are not consistent · {detail}");
            if (fix.Consistency == PvtConsistency.Ambiguous)
                return new(PositionTrustLevel.Caution, $"{AuthenticatedTitle} · AMBIGUOUS", $"{AmbiguityText(fix)} · {detail}");
            if (fix.Approximate)
                return new(PositionTrustLevel.Caution, $"{AuthenticatedTitle} · APPROXIMATE", $"Approximate position, weak signals · {detail}");
            if (!IsAdmissible(fix))
                return new(PositionTrustLevel.Caution, $"{AuthenticatedTitle} · WEAK GEOMETRY", detail);
            // Green also with four or five satellites, but the detail says how little the ranges were checked
            return new(PositionTrustLevel.Authenticated, AuthenticatedTitle, $"{RedundancyText(fix)} · {detail}");
        }

        int count = summary.UsableSvids.Count;
        string reason =
            !summary.HasTrustedPublicKey ? "Load the public key in Settings" :
            !summary.HasVerifiedKroot ? "Waiting for the signed OSNMA root key" :
            count < MinSatellites ? $"{count} of {MinSatellites} satellites authenticated" :
            $"{count} satellites authenticated, no position: {noFixReason ?? "no pseudoranges received"}";
        return hadFix
            ? new(PositionTrustLevel.Caution, "POSITION AUTHENTICATION LOST", reason)
            : new(PositionTrustLevel.NotAuthenticated, NotAuthenticatedTitle, reason);
    }
}
