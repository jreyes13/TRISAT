using System;
using System.Globalization;
using System.IO;
using System.Text;

namespace Trisat.Core.Services;

/// <summary>
/// Per-session text log: one file per TRISAT run, named <c>YYYYMMDD_HHMMSS_TRISAT.log</c> after the local start time.
/// The file is created exclusively: a run started in the same second gets <c>YYYYMMDD_HHMMSS_2_TRISAT.log</c>, and
/// the header carries a session id, so two runs never share a file (audit F30).
/// Each line is <c>UTC timestamp [CATEGORY] message</c>. Writing never throws: if the file cannot be written the
/// log disables itself and <see cref="LastError"/> says why.
/// </summary>
public sealed class SessionLogWriter : IDisposable
{
    /// <summary>
    /// Version of the line formats, in the header (audit F28). 2: <c>[RAWX]</c> is a UBX frame or a RAWX payload in hex,
    /// Android's <c>PHONE WN ...</c> text, or <c>SUMMARY WN ...</c> without ranges; <c>[CLOCK]</c> lines. Files without
    /// it are version 1.
    /// </summary>
    public const int Format = 2;

    private readonly object _sync = new();
    private StreamWriter? _writer;

    public SessionLogWriter(string? directory = null, DateTime? localStart = null, string appLabel = "TRISAT")
    {
        LogDirectory = directory ?? GetDefaultDirectory();
        _appLabel = appLabel;
        _baseName = $"{localStart ?? DateTime.Now:yyyyMMdd_HHmmss}";
        FilePath = Path.Combine(LogDirectory, $"{_baseName}_TRISAT.log");
        Open(localStart ?? DateTime.Now, note: "");
    }

    private readonly string _appLabel;
    private readonly string _baseName;

    public string LogDirectory { get; }
    public string FilePath { get; private set; }
    public string SessionId { get; } = Guid.NewGuid().ToString("N")[..8];
    public bool IsActive => _writer is not null;
    public string? LastError { get; private set; }

    /// <summary>When a line last reached the file (audit F31: shown so a stopped log does not go unnoticed).</summary>
    public DateTimeOffset? LastSavedUtc { get; private set; }
    public DateTimeOffset? StoppedAtUtc { get; private set; }

    /// <summary>One line for the screen: where the log goes and when data last reached it, or why it stopped.</summary>
    public string StatusText
    {
        get
        {
            var saved = LastSavedUtc is { } t ? $"last saved {t.ToLocalTime():HH:mm:ss}" : "nothing saved yet";
            var name = Path.GetFileName(FilePath);
            if (LastError is { } error)
                return $"STOPPED{(StoppedAtUtc is { } s ? $" at {s.ToLocalTime():HH:mm:ss}" : "")}: {error} · {saved} · {name} is incomplete";
            return _writer is null ? $"Closed · {name} · {saved}" : $"Recording to {name} · {saved}";
        }
    }

    /// <summary>After a write error: continues the session in a new file. Returns whether logging works again.</summary>
    public bool StartNewFile()
    {
        lock (_sync)
        {
            if (LastError is null) return _writer is not null;
            LastError = null;
            StoppedAtUtc = null;
            Open(DateTime.Now, note: " (new file after a write error)");
            return _writer is not null;
        }
    }

    private void Open(DateTime start, string note)
    {
        try
        {
            Directory.CreateDirectory(LogDirectory);
            FileStream? stream = null;
            for (var n = 1; stream is null; n++)
            {
                var candidate = Path.Combine(LogDirectory, n == 1 ? $"{_baseName}_TRISAT.log" : $"{_baseName}_{n}_TRISAT.log");
                try
                {
                    stream = new FileStream(candidate, FileMode.CreateNew, FileAccess.Write, FileShare.Read);
                    FilePath = candidate;
                }
                catch (IOException) when (File.Exists(candidate) && n < 99)
                {
                }
            }
            _writer = new StreamWriter(stream, new UTF8Encoding(encoderShouldEmitUTF8Identifier: true)) { AutoFlush = true };
            _writer.WriteLine($"# {_appLabel} session log · started {start:yyyy-MM-dd HH:mm:ss} local ({DateTimeOffset.Now:zzz}) · timestamps below are UTC · session {SessionId} · format {Format}{note}");
            LastSavedUtc = DateTimeOffset.UtcNow;
        }
        catch (Exception ex) when (ex is IOException or UnauthorizedAccessException or NotSupportedException)
        {
            Fail(ex.Message);
        }
    }

    private void Fail(string message)
    {
        LastError = message;
        StoppedAtUtc = DateTimeOffset.UtcNow;
        CloseWriter();
    }

    /// <summary>
    /// Closing writes out what is still buffered, which on a full disk fails again: that must not reach the app
    /// (audit F31, found by filling a real volume).
    /// </summary>
    private void CloseWriter()
    {
        try { _writer?.Dispose(); }
        catch (Exception ex) when (ex is IOException or ObjectDisposedException) { }
        _writer = null;
    }

    /// <summary>Documents\TRISAT\Logs (falls back to the temp folder).</summary>
    public static string GetDefaultDirectory()
    {
        var docs = Environment.GetFolderPath(Environment.SpecialFolder.MyDocuments);
        if (string.IsNullOrWhiteSpace(docs))
            docs = Path.GetTempPath();
        return Path.Combine(docs, "TRISAT", "Logs");
    }

    public void Write(string category, string message, DateTimeOffset? utc = null)
    {
        lock (_sync)
        {
            if (_writer is null) return;
            try
            {
                var ts = (utc ?? DateTimeOffset.UtcNow).UtcDateTime.ToString("yyyy-MM-ddTHH:mm:ss.fff'Z'", CultureInfo.InvariantCulture);
                _writer.WriteLine($"{ts} [{category}] {message}");
                LastSavedUtc = DateTimeOffset.UtcNow;
            }
            catch (Exception ex) when (ex is IOException or ObjectDisposedException)
            {
                Fail(ex.Message);
            }
        }
    }

    public void Dispose()
    {
        lock (_sync)
        {
            if (_writer is null) return;
            try { _writer.WriteLine($"# session closed {DateTime.Now:yyyy-MM-dd HH:mm:ss} local"); }
            catch (IOException) { }
            CloseWriter();
        }
    }
}
