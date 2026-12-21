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

        Assert.Equal(dir, Path.GetDirectoryName(path));
        Assert.StartsWith("20261208_090507_000_", Path.GetFileName(path));
        Assert.EndsWith("_TRISAT.log", path);
        var lines = File.ReadAllLines(path);
        Assert.StartsWith("# TRISAT session log", lines[0]);
        Assert.Equal("2026-12-08T08:05:08.123Z [RX] $GNGGA,test", lines[1]);
        Assert.Contains("[OSNMA] TagAuthenticated: example", lines[2]);
        Assert.StartsWith("# session closed", lines[^1]);
    }

    [Theory]
    [InlineData(0)]
    [InlineData(500)]
    public void SameSecondStarts_LeaveEarlierFilesUntouched(int offsetMillis)
    {
        var dir = Directory.CreateTempSubdirectory();
        try
        {
            var start = new DateTime(2026, 12, 8, 9, 5, 7, DateTimeKind.Local);
            var old = Path.Combine(dir.FullName, "20261208_090507_TRISAT.log");
            File.WriteAllText(old, "older log");
            string firstPath, secondPath;
            using (var first = new SessionLogWriter(dir.FullName, start))
            using (var second = new SessionLogWriter(dir.FullName, start.AddMilliseconds(offsetMillis)))
            {
                Assert.True(first.IsActive);
                Assert.True(second.IsActive);
                firstPath = first.FilePath;
                secondPath = second.FilePath;
                Assert.NotEqual(firstPath, secondPath);
                first.Write("SYS", "first marker");
                second.Write("SYS", "second marker");
            }

            Assert.Equal("older log", File.ReadAllText(old));
            Assert.Equal(3, dir.GetFiles("*_TRISAT.log").Length);
            Assert.Equal(3, File.ReadAllLines(firstPath).Length);
            Assert.Equal(3, File.ReadAllLines(secondPath).Length);
            Assert.Contains("first marker", File.ReadAllLines(firstPath)[1]);
            Assert.Contains("second marker", File.ReadAllLines(secondPath)[1]);
        }
        finally
        {
            dir.Delete(recursive: true);
        }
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
