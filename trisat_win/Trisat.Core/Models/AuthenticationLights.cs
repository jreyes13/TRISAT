using System;
using System.Collections.Generic;
using System.Linq;

namespace Trisat.Core.Models;

public enum LightColor { Red, Orange, Green, Blue, Off }

public sealed record AuthenticationLight(string Label, LightColor Color, string Description);

/// <summary>
/// Formula 1 style start lights, so the user sees that the wait of several minutes is moving. Six lights, as on
/// Android (AuthenticationLights.kt) and iOS/macOS (PositionTrust.swift):
///  - Key: red without the signed OSNMA root key, orange while OSNMA is received, green once it is verified.
///  - Four satellites: red without OSNMA, orange while OSNMA is received, green when authenticated.
///  - Position: red without one, blue when it is not authenticated, orange when it uses authenticated satellites,
///    green when authenticated. <see cref="PositionTrust"/> alone decides the green one.
/// </summary>
public sealed record AuthenticationLights(
    AuthenticationLight Key,
    IReadOnlyList<AuthenticationLight> Satellites,
    AuthenticationLight Position,
    string Hint)
{
    /// <summary>A satellite counts as "receiving OSNMA" when its last OSNMA page is at most this old.</summary>
    public const double SignalTimeoutSeconds = 30;

    public IReadOnlyList<AuthenticationLight> All => [Key, .. Satellites, Position];

    /// <summary>Six unlit lamps: the source can never authenticate (device location, predicted TLE sky).</summary>
    public static AuthenticationLights Standby(string hint) => new(
        new AuthenticationLight("Key", LightColor.Off, "standby"),
        Enumerable.Range(1, PositionTrust.MinSatellites)
            .Select(i => new AuthenticationLight($"Sat {i}", LightColor.Off, "standby")).ToList(),
        new AuthenticationLight("Position", LightColor.Off, "standby"),
        hint);

    /// <summary>Null when there is nothing to wait for: simulated data, device location or a failed OSNMA check.</summary>
    /// <param name="lastReceiverFixUtc">Arrival time of the last valid receiver fix (GGA), null without one.</param>
    public static AuthenticationLights? Evaluate(OsnmaLiveSummary summary, PositionTrust trust,
        AuthenticatedPositionFix? fix, DateTimeOffset? lastReceiverFixUtc, bool sourceCanAuthenticate, DateTimeOffset nowUtc)
    {
        if (!sourceCanAuthenticate || trust.Level == PositionTrustLevel.Alert)
            return null;

        var receiving = summary.SatelliteStatuses
            .Where(s => s.HasOsnmaSignal && (nowUtc - s.LastSeenUtc).TotalSeconds <= SignalTimeoutSeconds)
            .Select(s => s.Svid)
            .ToHashSet();
        bool hasSignal = receiving.Count > 0;

        var key = summary.HasVerifiedKroot
            ? new AuthenticationLight("Key", LightColor.Green, "OSNMA key verified")
            : summary.HasTrustedPublicKey && hasSignal
                ? new AuthenticationLight("Key", LightColor.Orange, "receiving the OSNMA key")
                : new AuthenticationLight("Key", LightColor.Red, "no OSNMA key");

        string hint =
            trust.Level == PositionTrustLevel.Authenticated ? trust.Detail :
            !summary.HasTrustedPublicKey ? "Load the public key in Settings" :
            !hasSignal ? "No Galileo OSNMA signal: go outdoors, with a clear view of the sky" :
            !summary.HasVerifiedKroot ? "Receiving the signed OSNMA root key" :
            trust.Detail;

        return new AuthenticationLights(key,
            SatelliteLights(summary, receiving, fix?.UsedSvids ?? [], hasSignal),
            PositionLight(trust, fix, lastReceiverFixUtc, nowUtc),
            hint);
    }

    /// <summary>Authenticated satellites first, the ones in the position before the others.</summary>
    private static List<AuthenticationLight> SatelliteLights(OsnmaLiveSummary summary, HashSet<int> receiving,
        IReadOnlyList<int> inPosition, bool hasSignal)
    {
        var authenticated = hasSignal ? summary.UsableSvids : [];
        var recent = summary.AuthenticatedSvids.ToHashSet();
        static string Name(int svid) => $"E{svid:D2}";
        var lights = authenticated
            .OrderBy(s => inPosition.Contains(s) ? 0 : 1).ThenBy(s => s)
            .Select(s => new AuthenticationLight(Name(s), LightColor.Green, recent.Contains(s)
                ? $"{Name(s)} authenticated"
                : $"{Name(s)} navigation data authenticated earlier, still valid"))
            .Concat(receiving.Where(s => !authenticated.Contains(s)).OrderBy(s => s)
                .Select(s => new AuthenticationLight(Name(s), LightColor.Orange, $"{Name(s)} receiving OSNMA")))
            .ToList();
        return Enumerable.Range(0, PositionTrust.MinSatellites)
            .Select(i => i < lights.Count
                ? lights[i]
                : new AuthenticationLight($"Sat {i + 1}", LightColor.Red, $"satellite {i + 1} without OSNMA"))
            .ToList();
    }

    private static AuthenticationLight PositionLight(PositionTrust trust, AuthenticatedPositionFix? fix,
        DateTimeOffset? lastReceiverFixUtc, DateTimeOffset nowUtc)
    {
        if (trust.Level == PositionTrustLevel.Authenticated)
            return new("Position", LightColor.Green, "position authenticated");
        bool partial = fix is not null
            && (nowUtc - fix.ReceivedUtc).TotalSeconds <= PositionTrust.MaxAgeSeconds
            && fix.Consistency != PvtConsistency.Failed;
        if (partial)
            return new("Position", LightColor.Orange, "position partly authenticated");
        bool receiverFix = lastReceiverFixUtc is { } t && (nowUtc - t).TotalSeconds <= PositionTrust.MaxAgeSeconds;
        return receiverFix
            ? new("Position", LightColor.Blue, "position not authenticated")
            : new("Position", LightColor.Red, "no position");
    }
}
