using System;
using Trisat.Core.Models;

namespace Trisat.Core.Parsers;

/// <summary>What the desktop consumers do with one line or datagram from a transport (audit F25).</summary>
public enum TransportVerdict
{
    /// <summary>Checksum valid (or a format without one, such as TRISAT JSON): the content may be used.</summary>
    Accepted,
    /// <summary>A NMEA-style sentence without <c>*HH</c>.</summary>
    MissingChecksum,
    /// <summary>The NMEA XOR or the UBX Fletcher-8 checksum does not match.</summary>
    BadChecksum,
    /// <summary>A UBX frame shorter than its length field says (cut by the transport).</summary>
    Partial,
    /// <summary>Not a format the desktop app reads.</summary>
    Unrecognised
}

/// <summary>
/// One place where the Windows and Linux apps check what a transport delivered before they use it (audit F25).
/// The bridges (f9p_bridge.py, the ESP32, the SXblue reader) only carry bytes; the consumer validates. The checksums
/// detect transmission errors only: nothing here authenticates the data. The format table is in
/// <c>docs/MULTIPLATFORM_USB_ARCHITECTURE.md</c>, "Transport formats and checksums".
/// </summary>
public static class TransportIntake
{
    /// <summary>
    /// Checks a text line. <c>$...*HH</c> sentences (NMEA, <c>$GALINAV</c>, <c>$GALE5</c>, <c>$PTRSRAWX</c>) need a valid
    /// XOR checksum; TRISAT JSON lines (<c>{...}</c>) have none and are accepted for the JSON parser to judge.
    /// </summary>
    public static TransportVerdict CheckLine(string? line)
    {
        if (string.IsNullOrWhiteSpace(line)) return TransportVerdict.Unrecognised;
        var s = line.Trim();
        if (s.StartsWith('{')) return TransportVerdict.Accepted;
        if (!s.StartsWith('$')) return TransportVerdict.Unrecognised;
        int star = s.LastIndexOf('*');
        if (star < 1 || star + 3 != s.Length) return TransportVerdict.MissingChecksum;
        return NmeaParser.VerifyChecksum(s) ? TransportVerdict.Accepted : TransportVerdict.BadChecksum;
    }

    /// <summary>Checks one whole UBX frame: sync, length (exact), Fletcher-8 over class, id, length and payload.</summary>
    public static TransportVerdict CheckUbxFrame(ReadOnlySpan<byte> frame)
    {
        if (frame.Length < 2 || frame[0] != 0xB5 || frame[1] != 0x62) return TransportVerdict.Unrecognised;
        if (frame.Length < 8) return TransportVerdict.Partial;
        int len = frame[4] | (frame[5] << 8);
        if (frame.Length < len + 8) return TransportVerdict.Partial;
        if (frame.Length > len + 8) return TransportVerdict.Unrecognised;
        var (a, b) = UbxF9pStream.CalculateChecksum(frame.Slice(2, len + 4));
        return frame[len + 6] == a && frame[len + 7] == b ? TransportVerdict.Accepted : TransportVerdict.BadChecksum;
    }

    /// <summary>
    /// Reads the Wi-Fi relay sentence <c>$PTRSRAWX,&lt;hex RAWX payload&gt;*HH</c> (ESP32 bridge, Windows relay).
    /// Returns null unless the checksum is valid and the payload holds every measurement its header announces.
    /// </summary>
    public static RawxEpoch? TryParseRawxRelay(string line, DateTimeOffset receivedUtc)
        => TryParseRawxRelay(line, receivedUtc, out _);

    /// <inheritdoc cref="TryParseRawxRelay(string, DateTimeOffset)"/>
    /// <param name="payload">The RAWX payload bytes, for the session log (a bare payload replays like a frame).</param>
    public static RawxEpoch? TryParseRawxRelay(string line, DateTimeOffset receivedUtc, out byte[]? payload)
    {
        payload = null;
        if (CheckLine(line) != TransportVerdict.Accepted) return null;
        var s = line.Trim();
        const string prefix = "$PTRSRAWX,";
        if (!s.StartsWith(prefix, StringComparison.Ordinal)) return null;
        var hex = s[prefix.Length..s.LastIndexOf('*')];
        if (hex.Length == 0 || hex.Length % 2 != 0) return null;
        byte[] bytes;
        try { bytes = Convert.FromHexString(hex); }
        catch (FormatException) { return null; }
        if (bytes.Length < 16 || bytes.Length != 16 + 32 * bytes[11]) return null;
        var epoch = UbxRawxParser.TryParsePayload(bytes, receivedUtc);
        if (epoch is not null) payload = bytes;
        return epoch;
    }
}
