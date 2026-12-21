using System;
using System.Collections.Generic;
using System.Linq;
using Trisat.Core.Models;

namespace Trisat.Core.Services;

/// <summary>
/// What the Windows and Linux apps write to the session log, in one place (audit F37): the same lines, in the same
/// format as Android and iPad/Mac, so a log from either desktop app replays and certifies the same way. The view
/// models keep their own screen state and call this for the log.
/// </summary>
public sealed class DesktopSessionRecorder : IDisposable
{
    private string? _lastOsnmaStatus;
    private string? _lastNoFixReason;

    private readonly GstClockService? _clock;
    private readonly Func<(DateTimeOffset Wall, double MonotonicSeconds)> _now;
    private string? _lastClock;
    private (DateTimeOffset Wall, double MonotonicSeconds) _lastMark;

    /// <param name="clock">The clock the OSNMA verifier checks keys against: its quality goes to the log (audit F18).</param>
    /// <param name="now">For tests: wall clock and a clock that never jumps.</param>
    public DesktopSessionRecorder(SessionLogWriter writer, GstClockService? clock = null,
        Func<(DateTimeOffset Wall, double MonotonicSeconds)>? now = null)
    {
        Writer = writer;
        _clock = clock;
        _now = now ?? (() => (DateTimeOffset.UtcNow, Environment.TickCount64 / 1000.0));
    }

    public SessionLogWriter Writer { get; }

    /// <summary>For the system log when the app starts: where the session log goes, or why it does not.</summary>
    public string StartupLine => Writer.IsActive
        ? $"[LOG] Session log: {Writer.FilePath}"
        : $"[LOG] Session log disabled: {Writer.LastError}";

    /// <summary>
    /// What is known about the clock that stamps the other lines: one <c>[CLOCK]</c> line when data starts, one a minute,
    /// and one at once when the clock is moved or synchronised. The same text on every platform. The monotonic time never
    /// jumps, so the reception time of each line can be checked against its neighbours.
    /// </summary>
    private void Clock()
    {
        if (_clock is null) return;
        var now = _now();
        string state = _clock.DescribeForLog();
        double jump = _lastClock is null ? 0
            : (now.Wall - _lastMark.Wall).TotalSeconds - (now.MonotonicSeconds - _lastMark.MonotonicSeconds);
        bool jumped = Math.Abs(jump) >= 0.5;
        if (state == _lastClock && !jumped && now.MonotonicSeconds - _lastMark.MonotonicSeconds < 60) return;
        _lastClock = state;
        _lastMark = now;
        Writer.Write("CLOCK", state + FormattableString.Invariant($" · monotonic {now.MonotonicSeconds:F3} s")
            + (state.StartsWith("source device clock", StringComparison.Ordinal)
                ? " · keys checked against the device clock" : " · keys checked against the network time")
            + (jumped ? FormattableString.Invariant($" · JUMP {jump:+0.000;-0.000} s") : string.Empty), now.Wall);
    }

    /// <summary>Every received line, even while the terminal view is paused.</summary>
    public void Rx(string line) => Writer.Write("RX", line);

    public void Sys(string line) => Writer.Write("SYS", line);

    public void Inav(GalileoINavMessage msg)
    {
        Clock();
        Writer.Write(
            msg.IsSimulated ? "INAV-SIMULATED" : "INAV",
            $"E{msg.Svid:D2} {msg.Band} WT{msg.SubmessageId} {(msg.CrcValid ? "CRC OK" : "CRC FAIL")} {Convert.ToHexString(msg.Data)}",
            msg.Timestamp);
    }

    public void OsnmaEvents(IEnumerable<OsnmaLiveEvent> events)
    {
        foreach (var ev in events)
            Writer.Write("OSNMA", $"{ev.Kind}: {ev.Message}", ev.Utc);
    }

    /// <summary>Writes the OSNMA status only when it changes.</summary>
    public void OsnmaStatus(string statusText, string details)
    {
        if (string.Equals(statusText, _lastOsnmaStatus, StringComparison.Ordinal)) return;
        _lastOsnmaStatus = statusText;
        Writer.Write("OSNMA-STATUS", $"{statusText} · {details}");
    }

    /// <summary>
    /// The epoch as received: a whole UBX-RXM-RAWX frame (serial, UDP datagram) or the bare payload of a
    /// <c>$PTRSRAWX</c> relay. Both replay (audit F28), so authenticated fixes can be recomputed offline.
    /// </summary>
    public void Rawx(byte[] frameOrPayload, DateTimeOffset receivedUtc)
    {
        Clock();
        Writer.Write("RAWX", Convert.ToHexString(frameOrPayload), receivedUtc);
    }

    /// <summary>Writes why there is no fix, once per distinct reason.</summary>
    public void NoFix(string reason, int authenticatedEphemerides, DateTimeOffset utc)
    {
        if (string.Equals(reason, _lastNoFixReason, StringComparison.Ordinal)) return;
        _lastNoFixReason = reason;
        Writer.Write("AUTH-PVT", $"NO FIX · {reason} · authenticated ephemerides {authenticatedEphemerides}", utc);
    }

    /// <summary>Time of the first computed fix since the session (or its last clear) began, whatever its colour.</summary>
    public DateTimeOffset? FirstFixUtc { get; private set; }

    /// <summary>Time of the first green fix: an amber one computed earlier does not count (audit F12).</summary>
    public DateTimeOffset? FirstAdmissibleFixUtc { get; private set; }

    /// <summary>Writes the fix, and says whether it was the first one and the first authenticated (green) one.</summary>
    public (bool First, bool FirstAdmissible) Fix(AuthenticatedPositionFix fix, DateTimeOffset utc)
    {
        bool firstFix = FirstFixUtc is null;
        bool firstAdmissible = FirstAdmissibleFixUtc is null && PositionTrust.IsAdmissible(fix);
        FirstFixUtc ??= utc;
        if (firstAdmissible)
            FirstAdmissibleFixUtc = utc;
        _lastNoFixReason = null;
        if (firstFix)
            Writer.Write("AUTH-PVT", "FIRST fix from authenticated navigation data", utc);
        if (firstAdmissible)
            Writer.Write("AUTH-PVT", "FIRST authenticated Galileo fix of the session", utc);
        Writer.Write("AUTH-PVT", FixLine(fix), utc);
        return (firstFix, firstAdmissible);
    }

    /// <summary>
    /// After the user clears the session state: the next status and no-fix reason are written again, and the next
    /// fixes are the first ones of the new session.
    /// </summary>
    public void Reset()
    {
        FirstFixUtc = null;
        FirstAdmissibleFixUtc = null;
        _lastOsnmaStatus = null;
        _lastNoFixReason = null;
    }

    /// <summary>The <c>[AUTH-PVT] FIX ...</c> line read by the replay, the web Log Analyzer and the certifier.</summary>
    public static string FixLine(AuthenticatedPositionFix fix)
    {
        string sats = string.Join(",", fix.UsedSvids.Select(s => $"E{s:D2}"));
        string excluded = fix.ExcludedSvids.Count > 0
            ? " · excluded (weak/inconsistent): " + string.Join(",", fix.ExcludedSvids.Select(s => $"E{s:D2}"))
            : string.Empty;
        string offset = fix.HorizontalOffsetToReceiverM is { } ho
            ? FormattableString.Invariant($" · vs receiver: {ho:F1} m horizontal, {fix.VerticalOffsetToReceiverM:+0.0;-0.0} m vertical")
            : string.Empty;
        return FormattableString.Invariant(
            $"FIX {fix.LatitudeDeg:F7},{fix.LongitudeDeg:F7},{fix.HeightM:F2} · {fix.Gst} · {fix.SatelliteCount} SVs {sats}{excluded} · {fix.ModeLabel} · PDOP {PositionTrust.LogPdop(fix.Pdop)} HDOP {fix.Hdop:F2} VDOP {fix.Vdop:F2} · RMS {fix.ResidualRmsM:F2} m · {fix.ConsistencyLabel}{offset}{fix.CnoText}");
    }

    public void Dispose() => Writer.Dispose();
}
