using Trisat.Core.Models;

namespace Trisat.Core.Engines;

/// <summary>
/// Predicted sky (SGP4, see <see cref="Sgp4DeepSpace"/>) and the DOP of its geometry. It is a prediction, not reception.
/// </summary>
public static class OrbitPropagator
{
    /// <summary>Satellites above the mask. Those without a number (spares) are left out: no receiver tracks them.</summary>
    public static IReadOnlyList<SatelliteInfo> PropagateToSkyplot(
        IReadOnlyList<TleData> tles,
        double timeOffsetHours,
        double observerLatitudeDeg,
        double observerLongitudeDeg,
        double elevationMaskDeg = 10.0,
        DateTimeOffset? referenceUtc = null)
    {
        var time = (referenceUtc ?? DateTimeOffset.UtcNow).AddHours(timeOffsetHours);
        var results = new List<SatelliteInfo>(tles.Count);
        foreach (var tle in tles)
        {
            GnssConstellation? kind = tle.Constellation switch
            {
                "GALILEO" => GnssConstellation.Galileo,
                "GPS" => GnssConstellation.Gps,
                "GLONASS" => GnssConstellation.Glonass,
                "BEIDOU" => GnssConstellation.BeiDou,
                _ => null
            };
            if (kind is not { } constellation || tle.Number is not { } number
                || tle.Orbit?.LookAngles(time, observerLatitudeDeg, observerLongitudeDeg) is not { } look
                || look.Elevation < elevationMaskDeg)
                continue;

            bool isGalileo = constellation == GnssConstellation.Galileo;
            bool inService = !isGalileo || !GnssSatelliteNumbers.GalileoOutOfService.Contains(number);
            results.Add(new SatelliteInfo(
                Id: $"{constellation}_{number}",
                Svid: number,
                Elevation: Math.Round(look.Elevation, 1),
                Azimuth: Math.Round(look.Azimuth, 1),
                // Estimate from the elevation alone, for the charts and the threat scenarios: nothing was received
                Cno: (int)Math.Round(28.0 + look.Elevation / 90.0 * 22.0),
                Constellation: constellation,
                UsedInFix: inService && look.Elevation >= 15.0,
                HasInav: isGalileo && inService));
        }

        return results
            .OrderBy(s => s.Constellation)
            .ThenBy(s => s.Svid)
            .ToList();
    }

    /// <summary>
    /// Computes Dilution of Precision (PDOP, HDOP, VDOP, GDOP) from visible satellite unit vectors via (H^T H)^-1.
    /// </summary>
    public static DopMetrics CalculateDop(IReadOnlyList<SatelliteInfo> satellites, double elevationMaskDeg = 10.0)
    {
        var usable = satellites.Where(s => s.Elevation >= elevationMaskDeg).ToList();
        if (usable.Count < 4)
            return new DopMetrics(null, null, null, null);

        // Build normal matrix N = H^T * H (4x4) in ENU + clock coordinates
        var n = new double[4, 4];
        foreach (var sat in usable)
        {
            double el = sat.Elevation * Math.PI / 180.0;
            double az = sat.Azimuth * Math.PI / 180.0;
            double cosEl = Math.Cos(el);

            double[] row =
            [
                cosEl * Math.Sin(az), // East
                cosEl * Math.Cos(az), // North
                Math.Sin(el),         // Up
                1.0                   // Clock
            ];

            for (int r = 0; r < 4; r++)
                for (int c = 0; c < 4; c++)
                    n[r, c] += row[r] * row[c];
        }

        if (!TryInvert4x4(n, out var q))
            return new DopMetrics(null, null, null, null);

        if (q[0, 0] < 0 || q[1, 1] < 0 || q[2, 2] < 0 || q[3, 3] < 0)
            return new DopMetrics(null, null, null, null);

        double hdop = Math.Sqrt(q[0, 0] + q[1, 1]);
        double vdop = Math.Sqrt(q[2, 2]);
        double pdop = Math.Sqrt(q[0, 0] + q[1, 1] + q[2, 2]);
        double gdop = Math.Sqrt(q[0, 0] + q[1, 1] + q[2, 2] + q[3, 3]);

        return new DopMetrics(
            Math.Round(pdop, 2),
            Math.Round(hdop, 2),
            Math.Round(vdop, 2),
            Math.Round(gdop, 2));
    }

    private static bool TryInvert4x4(double[,] matrix, out double[,] inverse)
    {
        var aug = new double[4, 8];
        for (int i = 0; i < 4; i++)
        {
            for (int j = 0; j < 4; j++)
                aug[i, j] = matrix[i, j];
            aug[i, i + 4] = 1.0;
        }

        for (int col = 0; col < 4; col++)
        {
            int pivot = col;
            double maxVal = Math.Abs(aug[col, col]);
            for (int row = col + 1; row < 4; row++)
            {
                double v = Math.Abs(aug[row, col]);
                if (v > maxVal)
                {
                    maxVal = v;
                    pivot = row;
                }
            }

            if (maxVal < 1e-9)
            {
                inverse = new double[4, 4];
                return false;
            }

            if (pivot != col)
            {
                for (int j = 0; j < 8; j++)
                    (aug[col, j], aug[pivot, j]) = (aug[pivot, j], aug[col, j]);
            }

            double div = aug[col, col];
            for (int j = 0; j < 8; j++)
                aug[col, j] /= div;

            for (int row = 0; row < 4; row++)
            {
                if (row == col) continue;
                double factor = aug[row, col];
                for (int j = 0; j < 8; j++)
                    aug[row, j] -= factor * aug[col, j];
            }
        }

        inverse = new double[4, 4];
        for (int i = 0; i < 4; i++)
            for (int j = 0; j < 4; j++)
                inverse[i, j] = aug[i, j + 4];
        return true;
    }
}
