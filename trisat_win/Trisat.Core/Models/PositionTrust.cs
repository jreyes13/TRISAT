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
            if (fix.Pdop > MaxPdop)
                return new(PositionTrustLevel.Caution, $"{AuthenticatedTitle} · WEAK GEOMETRY", detail);
            return new(PositionTrustLevel.Authenticated, AuthenticatedTitle, detail);
        }

        int count = summary.AuthenticatedSvids.Count;
        string reason =
            !summary.HasTrustedPublicKey ? "Load the EUSPA keys in Settings" :
            !summary.HasVerifiedKroot ? "Waiting for the signed OSNMA root key" :
            count < MinSatellites ? $"{count} of {MinSatellites} satellites authenticated" :
            $"{count} satellites authenticated, no position: {noFixReason ?? "no pseudoranges received"}";
        return hadFix
            ? new(PositionTrustLevel.Caution, "POSITION AUTHENTICATION LOST", reason)
            : new(PositionTrustLevel.NotAuthenticated, NotAuthenticatedTitle, reason);
    }
}
