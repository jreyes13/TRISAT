namespace Trisat.Core.Rf;

/// <summary>One second of RTL-SDR statistics (uncalibrated, relative dB).</summary>
public sealed record RfMeasurement(
    double PowerDb,
    double PeakToMedianDb,
    double ClippingPercent,
    float[] SpectrumDb,
    double SamplesPerSecond);

/// <summary>
/// Turns the rtl_tcp byte stream (interleaved unsigned 8-bit I/Q, offset 127.5) into one
/// <see cref="RfMeasurement"/> per second: mean power, spectral peak-to-median ratio (inner 80 % of the band,
/// without the RTL-SDR DC spike) and the share of clipped ADC samples. Same method as the iPad
/// (<c>RtlSdrInterferenceMonitor.swift</c>) and Android (<c>RfSpectrumAnalyzer.kt</c>) monitors.
/// Not thread-safe: feed it from one thread.
/// </summary>
public sealed class RfSpectrumAnalyzer
{
    public const int FftSize = 1024;

    private readonly Func<DateTimeOffset> _clock;
    private DateTimeOffset _windowStart;
    private double _sumPower;
    private long _sampleCount;
    private long _clippedBytes;
    private long _byteCount;
    private readonly double[] _spectrumAccumulator = new double[FftSize];
    private int _spectrumCount;
    private int _pendingByte = -1;
    private readonly double[] _window = new double[FftSize];
    private readonly double[] _re = new double[FftSize];
    private readonly double[] _im = new double[FftSize];
    private double[] _floats = Array.Empty<double>();

    public RfSpectrumAnalyzer(Func<DateTimeOffset>? clock = null)
    {
        _clock = clock ?? (() => DateTimeOffset.UtcNow);
        _windowStart = _clock();
        for (int k = 0; k < FftSize; k++) _window[k] = 0.5 - 0.5 * Math.Cos(2 * Math.PI * k / FftSize);
    }

    /// <summary>Consumes raw sample bytes; returns a measurement each time a one-second window closes.</summary>
    public RfMeasurement? Process(ReadOnlySpan<byte> raw)
    {
        _byteCount += raw.Length;
        int total = raw.Length + (_pendingByte >= 0 ? 1 : 0);
        int even = total - total % 2;
        if (_floats.Length < even) _floats = new double[even];
        int idx = 0;
        if (_pendingByte >= 0 && even > 0) _floats[idx++] = (_pendingByte - 127.5) / 127.5;
        foreach (byte b in raw)
        {
            if (b == 0 || b == 255) _clippedBytes++;
            if (idx < even) _floats[idx++] = (b - 127.5) / 127.5;
            else _pendingByte = b;
        }
        if (total % 2 == 0) _pendingByte = -1;

        int n = even / 2;
        if (n > 0)
        {
            double power = 0;
            for (int k = 0; k < even; k++) power += _floats[k] * _floats[k];
            _sumPower += power;
            _sampleCount += n;
            // A few FFTs per chunk are enough for a stable one-second average.
            int offset = 0, done = 0;
            while (offset + 2 * FftSize <= even && done < 4)
            {
                AccumulateSpectrum(offset);
                offset += 2 * FftSize * 8;
                done++;
            }
        }
        return (_clock() - _windowStart).TotalMilliseconds >= 1000 ? Emit() : null;
    }

    private void AccumulateSpectrum(int start)
    {
        for (int k = 0; k < FftSize; k++)
        {
            _re[k] = _floats[start + 2 * k] * _window[k];
            _im[k] = _floats[start + 2 * k + 1] * _window[k];
        }
        Fft(_re, _im);
        for (int k = 0; k < FftSize; k++) _spectrumAccumulator[k] += _re[k] * _re[k] + _im[k] * _im[k];
        _spectrumCount++;
    }

    private RfMeasurement? Emit()
    {
        var now = _clock();
        double elapsed = Math.Max((now - _windowStart).TotalSeconds, 0.001);
        try
        {
            if (_sampleCount == 0 || _spectrumCount == 0) return null;
            double power = 10 * Math.Log10(Math.Max(_sumPower / _sampleCount, 1e-12));
            var shifted = new double[FftSize];
            for (int k = 0; k < FftSize; k++)
                shifted[(k + FftSize / 2) % FftSize] = Math.Max(_spectrumAccumulator[k] / _spectrumCount, 1e-12);
            int lo = FftSize / 10, hi = FftSize - FftSize / 10, dc = FftSize / 2;
            var inner = new List<double>(hi - lo);
            for (int k = lo; k < hi; k++)
                if (Math.Abs(k - dc) > 3) inner.Add(shifted[k]);
            inner.Sort();
            double median = inner.Count == 0 ? 1 : inner[inner.Count / 2];
            double peak = inner.Count == 0 ? median : inner[^1];
            var display = new float[FftSize / 8];
            for (int g = 0; g < display.Length; g++)
            {
                double m = double.NegativeInfinity;
                for (int k = g * 8; k < Math.Min(g * 8 + 8, FftSize); k++) m = Math.Max(m, 10 * Math.Log10(shifted[k]));
                display[g] = (float)m;
            }
            return new RfMeasurement(
                power,
                10 * Math.Log10(peak / median),
                _byteCount > 0 ? 100.0 * _clippedBytes / _byteCount : 0,
                display,
                _sampleCount / elapsed);
        }
        finally
        {
            _windowStart = now;
            _sumPower = 0;
            _sampleCount = 0;
            _clippedBytes = 0;
            _byteCount = 0;
            Array.Clear(_spectrumAccumulator);
            _spectrumCount = 0;
        }
    }

    /// <summary>In-place iterative radix-2 FFT (length must be a power of two).</summary>
    public static void Fft(double[] re, double[] im)
    {
        int n = re.Length;
        for (int i = 1, j = 0; i < n; i++)
        {
            int bit = n >> 1;
            for (; (j & bit) != 0; bit >>= 1) j ^= bit;
            j ^= bit;
            if (i < j)
            {
                (re[i], re[j]) = (re[j], re[i]);
                (im[i], im[j]) = (im[j], im[i]);
            }
        }
        for (int len = 2; len <= n; len <<= 1)
        {
            double ang = -2 * Math.PI / len;
            double wRe = Math.Cos(ang), wIm = Math.Sin(ang);
            for (int s = 0; s < n; s += len)
            {
                double curRe = 1, curIm = 0;
                for (int k = 0; k < len / 2; k++)
                {
                    int a = s + k, b = s + k + len / 2;
                    double bRe = re[b] * curRe - im[b] * curIm;
                    double bIm = re[b] * curIm + im[b] * curRe;
                    re[b] = re[a] - bRe; im[b] = im[a] - bIm;
                    re[a] += bRe; im[a] += bIm;
                    double nRe = curRe * wRe - curIm * wIm;
                    curIm = curRe * wIm + curIm * wRe;
                    curRe = nRe;
                }
            }
        }
    }
}
