using System;
using System.IO;
using Trisat.Core.Services;
using Xunit;

namespace Trisat.Core.Tests;

public sealed class SessionLogWriterTests
{
    [Fact]
    public void Write_CreatesSessionFileNamedAfterLocalStart_WithUtcLines()
    {
        var dir = Path.Combine(Path.GetTempPath(), "trisat-tests", Path.GetRandomFileName());
        var start = new DateTime(2026, 12, 8, 9, 5, 7, DateTimeKind.Local);

        string path;
        using (var log = new SessionLogWriter(dir, start))
        {
            Assert.True(log.IsActive);
            path = log.FilePath;
            log.Write("RX", "$GNGGA,test", new DateTimeOffset(2026, 12, 8, 8, 5, 8, 123, TimeSpan.Zero));
            log.Write("OSNMA", "TagAuthenticated: example");
        }

        Assert.Equal(Path.Combine(dir, "20261208_090507_TRISAT.log"), path);
        var lines = File.ReadAllLines(path);
        Assert.StartsWith("# TRISAT session log", lines[0]);
        Assert.Equal("2026-12-08T08:05:08.123Z [RX] $GNGGA,test", lines[1]);
        Assert.Contains("[OSNMA] TagAuthenticated: example", lines[2]);
        Assert.StartsWith("# session closed", lines[^1]);
    }

    [Fact]
    public void ImmediateRestart_GetsItsOwnFileAndSessionId()
    {
        // Audit F30: a second run started in the same second must not append to the first run's file.
        var dir = Path.Combine(Path.GetTempPath(), "trisat-tests", Path.GetRandomFileName());
        var start = new DateTime(2026, 12, 8, 9, 5, 7, DateTimeKind.Local);
        string firstPath, secondPath, firstId, secondId;
        using (var first = new SessionLogWriter(dir, start))
        {
            first.Write("SYS", "run one");
            firstPath = first.FilePath;
            firstId = first.SessionId;
        }
        using (var second = new SessionLogWriter(dir, start))
        {
            second.Write("SYS", "run two");
            secondPath = second.FilePath;
            secondId = second.SessionId;
        }

        Assert.Equal(Path.Combine(dir, "20261208_090507_2_TRISAT.log"), secondPath);
        Assert.NotEqual(firstId, secondId);
        var firstText = File.ReadAllText(firstPath);
        var secondText = File.ReadAllText(secondPath);
        Assert.Contains($"· session {firstId}", firstText);
        Assert.Contains($"· session {secondId}", secondText);
        Assert.DoesNotContain("run two", firstText);
        Assert.DoesNotContain("run one", secondText);
    }

    [Fact]
    public void FailureToOpen_IsReportedAndANewFileResumes()
    {
        // Audit F31: a log that cannot write says so, and logging can continue in a new file.
        var root = Path.Combine(Path.GetTempPath(), "trisat-tests", Path.GetRandomFileName());
        Directory.CreateDirectory(root);
        var blocked = Path.Combine(root, "Logs");
        File.WriteAllText(blocked, "not a folder");
        using var log = new SessionLogWriter(blocked);
        Assert.False(log.IsActive);
        Assert.NotNull(log.LastError);
        Assert.StartsWith("STOPPED", log.StatusText);
        Assert.Contains("incomplete", log.StatusText);

        File.Delete(blocked);
        Assert.True(log.StartNewFile());
        log.Write("SYS", "after the error");
        Assert.StartsWith("Recording to ", log.StatusText);
        log.Dispose(); // Windows does not let ReadAllText open a file that is still open for writing
        var text = File.ReadAllText(log.FilePath);
        Assert.Contains("(new file after a write error)", text);
        Assert.Contains("[SYS] after the error", text);
    }

    [Fact]
    public void Write_AfterDispose_DoesNotThrow()
    {
        var dir = Path.Combine(Path.GetTempPath(), "trisat-tests", Path.GetRandomFileName());
        var log = new SessionLogWriter(dir);
        log.Dispose();
        log.Write("SYS", "ignored");
        Assert.False(log.IsActive);
    }
}
