using System.Globalization;

namespace Trisat.Core.Rf;

public enum RfLevel { Off, Learning, Clean, Elevated, Interference }

public static class RfLevelText
{
    public static string Label(this RfLevel level) => level switch
    {
        RfLevel.Learning => "LEARNING BASELINE",
        RfLevel.Clean => "CLEAN",
        RfLevel.Elevated => "ELEVATED",
        RfLevel.Interference => "INTERFERENCE",
        _ => "OFF"
    };
}

/// <summary>Result of classifying one measurement against the learned baseline.</summary>
public sealed record RfClassification(
    RfLevel Level,
    string Detail,
    double? RiseDb,
    double? NarrowbandExcessDb,
    // Session-log line when the level changed or the baseline was learned; null otherwise.
    string? LogLine);

/// <summary>
/// Learns a clean-band baseline, then rates each second as clean, elevated or interference. The thresholds
/// are heuristics on uncalibrated, relative dB, the same as on iPad and Android. The result is an RF warning
/// only: it never authenticates or rejects navigation data.
/// </summary>
public sealed class RfInterferenceClassifier
{
    public const double ElevatedRiseDb = 3.0;
    public const double InterferenceRiseDb = 6.0;
    public const double ElevatedNarrowbandDb = 6.0;
    public const double InterferenceNarrowbandDb = 12.0;
    public const double ElevatedClippingPercent = 0.5;
    public const double InterferenceClippingPercent = 2.0;
    public const int DefaultBaselineSeconds = 20;

    private readonly int _baselineSeconds;
    private readonly List<double> _learningPower = new();
    private readonly List<double> _learningPeak = new();
    private double? _baselinePeakDb;
    private RfLevel _lastLogged = RfLevel.Off;

    public RfInterferenceClassifier(int baselineSeconds = DefaultBaselineSeconds) => _baselineSeconds = baselineSeconds;

    public double? BaselineDb { get; private set; }

    public void Reset()
    {
        _learningPower.Clear();
        _learningPeak.Clear();
        BaselineDb = null;
        _baselinePeakDb = null;
        _lastLogged = RfLevel.Off;
    }

    public RfClassification Classify(RfMeasurement m)
    {
        if (BaselineDb is not double baseline || _baselinePeakDb is not double basePeak)
        {
            _learningPower.Add(m.PowerDb);
            _learningPeak.Add(m.PeakToMedianDb);
            string? log = null;
            if (_learningPower.Count >= _baselineSeconds)
            {
                BaselineDb = Median(_learningPower);
                _baselinePeakDb = Median(_learningPeak);
                log = string.Create(CultureInfo.InvariantCulture,
                    $"[RF] Baseline learned: power {BaselineDb:F1} dB (relative), peak-to-median {_baselinePeakDb:F1} dB");
            }
            return new RfClassification(RfLevel.Learning,
                $"Learning the clean-band baseline: {_learningPower.Count}/{_baselineSeconds} s. Keep known interference sources off.",
                null, null, log);
        }

        double rise = m.PowerDb - baseline;
        double narrow = m.PeakToMedianDb - basePeak;
        var level =
            rise >= InterferenceRiseDb || narrow >= InterferenceNarrowbandDb || m.ClippingPercent >= InterferenceClippingPercent
                ? RfLevel.Interference
                : rise >= ElevatedRiseDb || narrow >= ElevatedNarrowbandDb || m.ClippingPercent >= ElevatedClippingPercent
                    ? RfLevel.Elevated
                    : RfLevel.Clean;
        string detail = string.Create(CultureInfo.InvariantCulture,
            $"Wideband {rise:+0.0;-0.0;0.0} dB vs baseline · narrowband peak {narrow:+0.0;-0.0;0.0} dB · clipping {m.ClippingPercent:F2} %");
        string? line = null;
        if (level != _lastLogged)
        {
            _lastLogged = level;
            string word = level switch
            {
                RfLevel.Interference => "Interference alert",
                RfLevel.Elevated => "RF level elevated",
                _ => "RF band clean"
            };
            line = $"[RF] {word}: {detail}";
        }
        return new RfClassification(level, detail, rise, narrow, line);
    }

    public static double Median(IReadOnlyList<double> values)
    {
        var s = values.OrderBy(v => v).ToList();
        if (s.Count == 0) return 0;
        return s.Count % 2 == 1 ? s[s.Count / 2] : (s[s.Count / 2 - 1] + s[s.Count / 2]) / 2;
    }
}
