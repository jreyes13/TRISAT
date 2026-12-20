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
    public void Write_AfterDispose_DoesNotThrow()
    {
        var dir = Path.Combine(Path.GetTempPath(), "trisat-tests", Path.GetRandomFileName());
        var log = new SessionLogWriter(dir);
        log.Dispose();
        log.Write("SYS", "ignored");
        Assert.False(log.IsActive);
    }
}
