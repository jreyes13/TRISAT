using System.Text.Json;
using Trisat.Core.Models;

namespace Trisat.Core.Engines;

/// <summary>
/// Downloads live GNSS Two-Line Elements (Galileo, GPS, GLONASS, BeiDou) from CelesTrak
/// and caches them locally in JSON under %LOCALAPPDATA%\TRISAT.
/// </summary>
public sealed class TleService
{
    private static readonly IReadOnlyDictionary<string, string> CelestrakUrls = new Dictionary<string, string>
    {
        ["GALILEO"] = "https://celestrak.org/NORAD/elements/gp.php?GROUP=galileo&FORMAT=tle",
        ["GPS"] = "https://celestrak.org/NORAD/elements/gp.php?GROUP=gps-ops&FORMAT=tle",
        ["GLONASS"] = "https://celestrak.org/NORAD/elements/gp.php?GROUP=glo-ops&FORMAT=tle",
        ["BEIDOU"] = "https://celestrak.org/NORAD/elements/gp.php?GROUP=beidou&FORMAT=tle"
    };

    private static readonly JsonSerializerOptions JsonOptions = new()
    {
        WriteIndented = false,
        PropertyNameCaseInsensitive = true
    };

    private readonly HttpClient _httpClient;
    private readonly string _cacheFilePath;

    public TleService(HttpClient? httpClient = null, string? cacheFilePath = null)
    {
        _httpClient = httpClient ?? CreateDefaultHttpClient();
        _cacheFilePath = cacheFilePath ?? GetDefaultCachePath();
    }

    private static HttpClient CreateDefaultHttpClient()
    {
        var client = new HttpClient { Timeout = TimeSpan.FromSeconds(15) };
        client.DefaultRequestHeaders.UserAgent.ParseAdd("TRISAT-Windows/2.4");
        return client;
    }

    public static string GetDefaultCachePath()
    {
        var baseDir = Environment.GetFolderPath(Environment.SpecialFolder.LocalApplicationData);
        if (string.IsNullOrWhiteSpace(baseDir))
            baseDir = Path.GetTempPath();
        return Path.Combine(baseDir, "TRISAT", "tle_cache.json");
    }

    public TleCacheSnapshot? LoadCached()
    {
        try
        {
            if (!File.Exists(_cacheFilePath))
                return null;
            var json = File.ReadAllText(_cacheFilePath);
            var snapshot = JsonSerializer.Deserialize<TleCacheSnapshot>(json, JsonOptions);
            var usable = snapshot?.Elements?.Where(t => t.Orbit is not null).ToList();
            return usable is { Count: > 0 } ? snapshot! with { Elements = usable } : null;
        }
        catch
        {
            return null;
        }
    }

    public void SaveCache(TleCacheSnapshot snapshot)
    {
        try
        {
            var dir = Path.GetDirectoryName(_cacheFilePath);
            if (!string.IsNullOrWhiteSpace(dir))
                Directory.CreateDirectory(dir);
            var json = JsonSerializer.Serialize(snapshot, JsonOptions);
            File.WriteAllText(_cacheFilePath, json);
        }
        catch
        {
            // Cache persistence is best-effort
        }
    }

    public async Task<TleCacheSnapshot?> FetchAllOrbitsAsync(CancellationToken ct = default)
    {
        var all = new List<TleData>();
        var previous = LoadCached()?.Elements ?? [];
        bool anyDownloaded = false;

        foreach (var (constellation, url) in CelestrakUrls)
        {
            IReadOnlyList<TleData> fresh = [];
            try
            {
                fresh = ParseTleText(await _httpClient.GetStringAsync(url, ct).ConfigureAwait(false), constellation);
            }
            catch
            {
                // Continue with the remaining constellations if one endpoint fails
            }

            // A constellation that cannot be downloaded keeps the orbits it had
            anyDownloaded |= fresh.Count > 0;
            all.AddRange(fresh.Count > 0 ? fresh : previous.Where(t => t.Constellation == constellation));
        }

        if (!anyDownloaded)
            return null;

        var snapshot = new TleCacheSnapshot(DateTimeOffset.UtcNow, all);
        SaveCache(snapshot);
        return snapshot;
    }

    /// <summary>Groups of name, line 1 and line 2. Sets with a wrong checksum are left out.</summary>
    public static IReadOnlyList<TleData> ParseTleText(string rawText, string constellation)
    {
        var results = new List<TleData>();
        var lines = rawText.Split(new[] { '\r', '\n' }, StringSplitOptions.RemoveEmptyEntries | StringSplitOptions.TrimEntries);
        for (int i = 2; i < lines.Length; i++)
        {
            if (!lines[i - 1].StartsWith("1 ", StringComparison.Ordinal) || !lines[i].StartsWith("2 ", StringComparison.Ordinal))
                continue;
            var tle = new TleData(lines[i - 2], constellation.ToUpperInvariant(), lines[i - 1], lines[i]);
            if (tle.Orbit is not null)
                results.Add(tle);
        }
        return results;
    }
}
