using System.Globalization;
using System.Text.RegularExpressions;

namespace Trisat.Core.Engines;

/// <summary>
/// The number a receiver gives to a satellite, from its name in the CelesTrak element sets.
/// The same tables are in `TleDownloader.swift`, `GnssSatelliteNumbers.kt` and `trisat_web/src/core/orbitMath.ts`.
/// </summary>
public static partial class GnssSatelliteNumbers
{
    /// <summary>Galileo SV ID by GSAT number. European GNSS Service Centre, constellation information, 2026-12-22.</summary>
    private static readonly Dictionary<int, int> Galileo = new()
    {
        [101] = 11, [102] = 12, [103] = 19, [104] = 20, [201] = 18, [202] = 14, [203] = 26, [204] = 22, [205] = 24,
        [206] = 30, [207] = 7, [208] = 8, [209] = 9, [210] = 1, [211] = 2, [212] = 3, [213] = 4, [214] = 5, [215] = 21,
        [216] = 25, [217] = 27, [218] = 31, [219] = 36, [220] = 13, [221] = 15, [222] = 33, [223] = 34, [224] = 10,
        [225] = 29, [226] = 23, [227] = 6, [232] = 16, [233] = 28, [234] = 32
    };

    /// <summary>Galileo satellites in orbit but out of service on that date ("NOT USABLE").</summary>
    public static readonly IReadOnlySet<int> GalileoOutOfService = new HashSet<int> { 1, 9, 14, 18, 22 };

    /// <summary>
    /// GLONASS orbital slot by satellite number. In December 2026 a ZED-F9P reported these slots within 1 degree of the
    /// predicted satellite (1 and 13 within 5 degrees); 3 and 18 were not heard and come from the spacing inside the plane.
    /// Spares without a slot (720 and 733 on 2026-12-22) are left out: they have no number.
    /// </summary>
    private static readonly Dictionary<int, int> Glonass = new()
    {
        [730] = 1, [747] = 2, [744] = 3, [759] = 4, [756] = 5, [704] = 6, [745] = 7, [703] = 8, [702] = 9, [723] = 10,
        [705] = 11, [758] = 12, [721] = 13, [752] = 14, [757] = 15, [761] = 16, [751] = 17, [754] = 18, [707] = 19,
        [708] = 20, [755] = 21, [706] = 22, [760] = 24
    };

    /// <summary>Null when the name gives no number: a number is never made up from the order in the file.</summary>
    public static int? Number(string name, string constellation) => constellation.ToUpperInvariant() switch
    {
        "GALILEO" => Lookup(Galileo, Digits(GsatRegex(), name)),
        "GPS" => Digits(PrnRegex(), name),
        "GLONASS" => Lookup(Glonass, Digits(GlonassRegex(), name)),
        "BEIDOU" => Digits(BeiDouRegex(), name),
        _ => null
    };

    private static int? Lookup(Dictionary<int, int> table, int? key) =>
        key is { } k && table.TryGetValue(k, out var number) ? number : null;

    private static int? Digits(Regex regex, string text)
    {
        var match = regex.Match(text);
        return match.Success ? int.Parse(match.Groups[1].ValueSpan, NumberStyles.None, CultureInfo.InvariantCulture) : null;
    }

    [GeneratedRegex(@"GSAT([0-9]{4})", RegexOptions.IgnoreCase | RegexOptions.CultureInvariant)]
    private static partial Regex GsatRegex();

    [GeneratedRegex(@"PRN\s*([0-9]{1,2})", RegexOptions.IgnoreCase | RegexOptions.CultureInvariant)]
    private static partial Regex PrnRegex();

    [GeneratedRegex(@"\(([0-9]{3})K?\)", RegexOptions.IgnoreCase | RegexOptions.CultureInvariant)]
    private static partial Regex GlonassRegex();

    [GeneratedRegex(@"\(C([0-9]{1,2})\)", RegexOptions.IgnoreCase | RegexOptions.CultureInvariant)]
    private static partial Regex BeiDouRegex();
}
