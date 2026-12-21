using System;
using System.Buffers.Binary;
using Trisat.Core.Parsers;
using Xunit;

namespace Trisat.Core.Tests;

/// <summary>Valid, partial and bad-checksum input for every transport format the desktop apps read (audit F25).</summary>
public sealed class TransportIntakeTests
{
    private static byte[] RawxFrame()
    {
        var payload = new byte[16 + 32];
        BinaryPrimitives.WriteDoubleLittleEndian(payload, 345600.5);
        BinaryPrimitives.WriteUInt16LittleEndian(payload.AsSpan(8), 2400);
        payload[10] = 18;
        payload[11] = 1;
        var m = payload.AsSpan(16, 32);
        BinaryPrimitives.WriteDoubleLittleEndian(m, 23_500_000.25);
        m[20] = 2; m[21] = 11; m[22] = 1; m[26] = 44; m[27] = 0x03; m[30] = 0x01;
        return UbxF9pStream.BuildUbxMessage(UbxRawxParser.MsgClass, UbxRawxParser.MsgId, payload);
    }

    [Fact]
    public void Nmea_ValidMissingAndBadChecksums()
    {
        var gga = NmeaParser.FormatSentence("GNGGA,120000.00,4138.2680,N,00352.1340,W,1,10,0.88,837.0,M,48.0,M,,");
        Assert.Equal(TransportVerdict.Accepted, TransportIntake.CheckLine(gga));
        Assert.Equal(TransportVerdict.Accepted, TransportIntake.CheckLine(gga + "\r\n"));
        Assert.Equal(TransportVerdict.MissingChecksum, TransportIntake.CheckLine(gga[..gga.IndexOf('*')]));
        // One flipped character in the body: the XOR no longer matches
        Assert.Equal(TransportVerdict.BadChecksum, TransportIntake.CheckLine(gga.Replace("4138", "4139")));
        // Cut inside the checksum
        Assert.Equal(TransportVerdict.MissingChecksum, TransportIntake.CheckLine(gga[..^1]));
        Assert.Equal(TransportVerdict.Accepted, TransportIntake.CheckLine("{\"type\":\"status\"}"));
        Assert.Equal(TransportVerdict.Unrecognised, TransportIntake.CheckLine("hello"));
    }

    [Fact]
    public void Galinav_BadChecksumIsRejected()
    {
        var galinav = NmeaParser.FormatSentence("GALINAV,11,2,028210492204E060610BDF26D77B5BF8C9CBFCF70422081475FD445DF000,827BB238C8");
        Assert.Equal(TransportVerdict.Accepted, TransportIntake.CheckLine(galinav));
        var star = galinav.LastIndexOf('*');
        var wrong = galinav[..(star + 1)] + (galinav[star + 1] == '0' ? "1" : "0") + galinav[(star + 2)..];
        Assert.Equal(TransportVerdict.BadChecksum, TransportIntake.CheckLine(wrong));
    }

    [Fact]
    public void Ubx_ValidPartialAndBadChecksum()
    {
        var frame = RawxFrame();
        Assert.Equal(TransportVerdict.Accepted, TransportIntake.CheckUbxFrame(frame));
        Assert.Equal(TransportVerdict.Partial, TransportIntake.CheckUbxFrame(frame.AsSpan(0, frame.Length - 3)));
        Assert.Equal(TransportVerdict.Partial, TransportIntake.CheckUbxFrame(frame.AsSpan(0, 5)));
        var bad = (byte[])frame.Clone();
        bad[20] ^= 0x01;
        Assert.Equal(TransportVerdict.BadChecksum, TransportIntake.CheckUbxFrame(bad));
        Assert.Equal(TransportVerdict.Unrecognised, TransportIntake.CheckUbxFrame(new byte[] { 0x24, 0x47 }));
    }

    [Fact]
    public void Sfrbx_DecoderRejectsAFrameWithABadChecksum()
    {
        var payload = new byte[8 + 32];
        payload[0] = 2; payload[1] = 11; payload[2] = 1; payload[4] = 8;
        var frame = UbxF9pStream.BuildUbxMessage(0x02, 0x13, payload);
        Assert.NotNull(UbxF9pStream.TryDecodeGalileoSfrbx(frame));
        frame[^1] ^= 0xFF;
        Assert.Null(UbxF9pStream.TryDecodeGalileoSfrbx(frame));
        Assert.Null(UbxF9pStream.TryDecodeGalileoSfrbx(frame.AsSpan(0, frame.Length - 4)));
    }

    [Fact]
    public void RawxRelay_ValidPartialAndBadChecksum()
    {
        var sentence = UbxRawxParser.BuildGalileoRelaySentence(RawxFrame())!;
        var epoch = TransportIntake.TryParseRawxRelay(sentence, DateTimeOffset.UtcNow);
        Assert.NotNull(epoch);
        Assert.Equal(11, epoch!.Measurements[0].SvId);

        // Cut by the transport: the remaining hex is re-checksummed, so only the length check can catch it
        var star = sentence.LastIndexOf('*');
        var cut = NmeaParser.FormatSentence(sentence[1..(star - 8)]);
        Assert.Null(TransportIntake.TryParseRawxRelay(cut, DateTimeOffset.UtcNow));

        var wrong = sentence[..(star + 1)] + (sentence[star + 1] == '0' ? "1" : "0") + sentence[(star + 2)..];
        Assert.Null(TransportIntake.TryParseRawxRelay(wrong, DateTimeOffset.UtcNow));
        Assert.Null(TransportIntake.TryParseRawxRelay(sentence[..star], DateTimeOffset.UtcNow));
    }
}
