using Trisat.Core.Engines;
using Trisat.Core.Models;
using Xunit;

namespace Trisat.Core.Tests;

public sealed class OrbitAndDopTests
{
    [Fact]
    public void CalculateDop_WellDistributedGeometry_ProducesReasonableValues()
    {
        var sats = new List<SatelliteInfo>
        {
            new("E02", 2, 75, 0, 46, GnssConstellation.Galileo, true, true),
            new("E11", 11, 30, 0, 42, GnssConstellation.Galileo, true, true),
            new("E19", 19, 30, 120, 41, GnssConstellation.Galileo, true, true),
            new("E24", 24, 30, 240, 43, GnssConstellation.Galileo, true, true),
            new("G03", 3, 45, 60, 44, GnssConstellation.Gps, true, false),
            new("G14", 14, 45, 300, 42, GnssConstellation.Gps, true, false)
        };

        var dop = OrbitPropagator.CalculateDop(sats);

        Assert.NotNull(dop.Hdop);
        Assert.NotNull(dop.Vdop);
        Assert.NotNull(dop.Pdop);
        Assert.NotNull(dop.Gdop);
        Assert.InRange(dop.Hdop!.Value, 0.5, 2.5);
        Assert.InRange(dop.Pdop!.Value, 0.8, 3.5);
        Assert.True(dop.Gdop >= dop.Pdop);
    }
}
