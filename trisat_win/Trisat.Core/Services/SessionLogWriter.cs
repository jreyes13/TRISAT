using System;
using System.Globalization;
using System.IO;
using System.Text;

namespace Trisat.Core.Services;

/// <summary>
/// Per-session text log: one file per TRISAT run, named with the local start time and a unique ID.
/// Each line is <c>UTC timestamp [CATEGORY] message</c>. Writing never throws: if the file cannot be written the
/// log disables itself and <see cref="LastError"/> says why.
/// </summary>
public sealed class SessionLogWriter : IDisposable
{
    private readonly object _sync = new();
    private StreamWriter? _writer;

    public SessionLogWriter(string? directory = null, DateTime? localStart = null, string appLabel = "TRISAT")
    {
        LogDirectory = directory ?? GetDefaultDirectory();
        var start = localStart ?? DateTime.Now;
        var stamp = start.ToString("yyyyMMdd_HHmmss_fff", CultureInfo.InvariantCulture);
        FilePath = Path.Combine(LogDirectory, $"{stamp}_{Guid.NewGuid():D}_TRISAT.log");

        try
        {
            Directory.CreateDirectory(LogDirectory);
            var stream = new FileStream(FilePath, FileMode.CreateNew, FileAccess.Write, FileShare.Read);
            _writer = new StreamWriter(stream, new UTF8Encoding(encoderShouldEmitUTF8Identifier: true)) { AutoFlush = true };
            _writer.WriteLine($"# {appLabel} session log · started {start:yyyy-MM-dd HH:mm:ss} local ({DateTimeOffset.Now:zzz}) · timestamps below are UTC");
        }
        catch (Exception ex) when (ex is IOException or UnauthorizedAccessException or NotSupportedException)
        {
            LastError = ex.Message;
            _writer = null;
        }
    }

    public string LogDirectory { get; }
    public string FilePath { get; }
    public bool IsActive => _writer is not null;
    public string? LastError { get; private set; }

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
            }
            catch (Exception ex) when (ex is IOException or ObjectDisposedException)
            {
                LastError = ex.Message;
                _writer.Dispose();
                _writer = null;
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
            _writer.Dispose();
            _writer = null;
        }
    }
}
