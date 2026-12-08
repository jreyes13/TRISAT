using System.Buffers.Binary;
using Trisat.Core.Parsers;
using Xunit;

namespace Trisat.Core.Tests;

public sealed class UbxRawxParserTests
{
    private static byte[] BuildRawxFrame(params (int GnssId, int SvId, int SigId, double Pr, int Cno)[] meas)
    {
        var payload = new byte[16 + 32 * meas.Length];
        BinaryPrimitives.WriteDoubleLittleEndian(payload, 345600.5);
        BinaryPrimitives.WriteUInt16LittleEndian(payload.AsSpan(8), 2400);
        payload[10] = 18;
        payload[11] = (byte)meas.Length;
        payload[12] = 0x01;
        for (int i = 0; i < meas.Length; i++)
        {
            var m = payload.AsSpan(16 + 32 * i, 32);
            BinaryPrimitives.WriteDoubleLittleEndian(m, meas[i].Pr);
            m[20] = (byte)meas[i].GnssId;
            m[21] = (byte)meas[i].SvId;
            m[22] = (byte)meas[i].SigId;
            m[26] = (byte)meas[i].Cno;
            m[27] = 0x03; // prStdev 0.08 m
            m[30] = 0x01; // pseudorange valid
        }

        var frame = new byte[payload.Length + 8];
        frame[0] = 0xB5; frame[1] = 0x62; frame[2] = UbxRawxParser.MsgClass; frame[3] = UbxRawxParser.MsgId;
        frame[4] = (byte)payload.Length; frame[5] = (byte)(payload.Length >> 8);
        payload.CopyTo(frame, 6);
        byte a = 0, b = 0;
        for (int i = 2; i < 6 + payload.Length; i++) { a += frame[i]; b += a; }
        frame[^2] = a; frame[^1] = b;
        return frame;
    }

    [Fact]
    public void RelaySentence_KeepsOnlyGalileoMeasurementsAndParsesBack()
    {
        var frame = BuildRawxFrame((0, 5, 0, 21_000_000.0, 40), (2, 11, 1, 23_500_000.25, 44), (2, 11, 6, 23_500_003.5, 41));

        var sentence = UbxRawxParser.BuildGalileoRelaySentence(frame);

        Assert.NotNull(sentence);
        Assert.StartsWith("$PTRSRAWX,", sentence);
        var hex = sentence![10..sentence.IndexOf('*')];
        var epoch = UbxRawxParser.TryParsePayload(Convert.FromHexString(hex), DateTimeOffset.UtcNow);
        Assert.NotNull(epoch);
        Assert.Equal(2400, epoch!.Week);
        Assert.Equal(2, epoch.Measurements.Count);
        Assert.All(epoch.Measurements, m => Assert.Equal(2, m.GnssId));
        Assert.Equal(23_500_000.25, epoch.Measurements[0].PseudorangeM);
        Assert.Equal(0.08, epoch.Measurements[0].PseudorangeStdevM, 6);
    }

    [Fact]
    public void RelaySentence_NoGalileo_ReturnsNull()
    {
        var frame = BuildRawxFrame((0, 5, 0, 21_000_000.0, 40));
        Assert.Null(UbxRawxParser.BuildGalileoRelaySentence(frame));
    }
}
