using System.Text.Json.Serialization;
using Trisat.Core.Engines;

namespace Trisat.Core.Models;

/// <summary>
/// One satellite of a CelesTrak element set (TLE).
/// </summary>
public sealed record TleData(string Name, string Constellation, string Line1, string Line2)
{
    /// <summary>The number receivers use (PRN, SV ID or GLONASS slot); null when the satellite has none.</summary>
    [JsonIgnore]
    public int? Number { get; } = GnssSatelliteNumbers.Number(Name, Constellation);

    /// <summary>Null when the two lines are damaged or describe another kind of orbit.</summary>
    [JsonIgnore]
    public Sgp4DeepSpace? Orbit { get; } = Sgp4DeepSpace.Parse(Line1, Line2);
}

/// <summary>
/// Persisted TLE cache container stored under %LOCALAPPDATA%\TRISAT.
/// </summary>
public sealed record TleCacheSnapshot(
    DateTimeOffset DownloadedAtUtc,
    IReadOnlyList<TleData> Elements)
{
    /// <summary>Median epoch of the orbits, which is what decides how good the prediction is.</summary>
    [JsonIgnore]
    public DateTimeOffset? Epoch
    {
        get
        {
            var epochs = Elements.Where(e => e.Orbit is not null).Select(e => e.Orbit!.Epoch).Order().ToList();
            return epochs.Count == 0 ? null : epochs[epochs.Count / 2];
        }
    }

    /// <summary>For example "126 satellites, orbits 3 days old".</summary>
    public string Describe(DateTimeOffset now)
    {
        int days = Epoch is { } epoch ? Math.Max(0, (int)(now - epoch).TotalDays) : 0;
        return FormattableString.Invariant($"{Elements.Count} satellites, orbits {days} days old{(days > 14 ? ": refresh them" : "")}");
    }
}
