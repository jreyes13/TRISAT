using System.Text;
using Trisat.Core.Parsers;
using Xunit;

namespace Trisat.Core.Tests;

public sealed class UbxF9pStreamTests
{
    [Fact]
    public void Feed_MixedFragmentedNmeaAndUbx_FramesBothCleanly()
    {
        var stream = new UbxF9pStream();
        var nmea = Encoding.ASCII.GetBytes("$GNGGA,120000.00,4138.2680,N,00352.1340,W,1,08,1.0,837.0,M,48.0,M,,*63\r\n");

        // Build a valid UBX-RXM-SFRBX Galileo packet (gnssId=2, svId=11, numWords=8)
        var sfrbxPayload = new byte[8 + 32];
        sfrbxPayload[0] = 2;  // Galileo
        sfrbxPayload[1] = 11; // SVID E11
        sfrbxPayload[4] = 8;  // 8 x 32-bit words
        // Word 0 (little-endian): even/odd=0, page type=0, wordType = 4 in bits 29..24 => MSB byte 0x04
        sfrbxPayload[8] = 0xAB;
        sfrbxPayload[9] = 0xCD;
        sfrbxPayload[10] = 0xEF;
        sfrbxPayload[11] = 0x04;

        var ubx = UbxF9pStream.BuildUbxMessage(0x02, 0x13, sfrbxPayload);
        var combined = new byte[] { 0x00, 0xFF }.Concat(nmea).Concat(ubx).ToArray();

        // Feed byte-by-byte to stress fragmentation handling
        var received = new List<FramedPacket>();
        foreach (byte b in combined)
            received.AddRange(stream.Feed([b]));

        Assert.Equal(2, received.Count);
        Assert.Equal(FramedPacketKind.Nmea, received[0].Kind);
        Assert.StartsWith("$GNGGA,", received[0].AsAsciiText());

        Assert.Equal(FramedPacketKind.Ubx, received[1].Kind);
        var decoded = UbxF9pStream.TryDecodeGalileoSfrbx(received[1].RawBytes);
        Assert.NotNull(decoded);
        Assert.Equal(11, decoded.Value.Message.Svid);
        Assert.Equal(4, decoded.Value.Message.SubmessageId);
        Assert.Equal(32, decoded.Value.Message.Data.Length);
        Assert.StartsWith("$GALINAV,11,4,", decoded.Value.GalinavSentence);
        Assert.True(NmeaParser.VerifyChecksum(decoded.Value.GalinavSentence));
    }

    [Fact]
    public void BuildConfigurationSequences_ProduceValidUbxChecksums()
    {
        var initSeq = UbxF9pStream.BuildEnableNavigationSequence();
        var resetSeq = UbxF9pStream.BuildFactoryResetSequence();

        Assert.True(initSeq.Count >= 7);
        Assert.True(resetSeq.Count >= 11);

        foreach (var msg in initSeq.Concat(resetSeq))
        {
            Assert.Equal(0xB5, msg[0]);
            Assert.Equal(0x62, msg[1]);
            var (ckA, ckB) = UbxF9pStream.CalculateChecksum(msg.AsSpan(2, msg.Length - 4));
            Assert.Equal(ckA, msg[^2]);
            Assert.Equal(ckB, msg[^1]);
        }
    }

    [Fact]
    public void TryDecodeGalileoSfrbx_SigIdFiltering_KeepsOsnmaStrictlyOnE1B()
    {
        var wt5 = GalileoINavParser.BuildWordType5(wn: 1300, tow: 123456);
        var words = GalileoINavParser.BuildUbxSfrbxPayloadWords(wt5, 0x82, [0xDE, 0xAD, 0xBE, 0xEF]);

        byte[] BuildSfrbx(byte sigId, byte numWords = 8)
        {
            var payload = new byte[8 + numWords * 4];
            payload[0] = 2;        // Galileo
            payload[1] = 11;       // E11
            payload[2] = sigId;
            payload[4] = numWords;
            Buffer.BlockCopy(words, 0, payload, 8, Math.Min(words.Length, numWords * 4));
            return UbxF9pStream.BuildUbxMessage(0x02, 0x13, payload);
        }

        // sigId = 1 (E1-B): GAL_E1 with OSNMA intact
        var e1b = UbxF9pStream.TryDecodeGalileoSfrbx(BuildSfrbx(sigId: 1));
        Assert.NotNull(e1b);
        Assert.Equal("GAL_E1", e1b.Value.Message.Band);
        Assert.True(e1b.Value.Message.CrcValid);
        Assert.Equal("82", e1b.Value.Message.OsnmaHkrootHex);
        Assert.Equal("DEADBEEF", e1b.Value.Message.OsnmaMackHex);
        Assert.StartsWith("$GALINAV,11,5,", e1b.Value.GalinavSentence);
        Assert.Contains(",82DEADBEEF*", e1b.Value.GalinavSentence);

        var e1Term = UbxF9pStream.FormatSfrbxTerminalLine(e1b.Value.Message);
        Assert.False(e1Term.StartsWith('$'));
        Assert.False(e1Term.StartsWith('{'));
        Assert.Equal("[UBX-RXM-SFRBX] E11 E1-B WT 5 CRC OK OSNMA 82DEADBEEF", e1Term);

        // sigId = 5 (E5b-I): GAL_E5B, OSNMA stripped, $GALE5 relay sentence
        var e5b = UbxF9pStream.TryDecodeGalileoSfrbx(BuildSfrbx(sigId: 5));
        Assert.NotNull(e5b);
        Assert.Equal("GAL_E5B", e5b.Value.Message.Band);
        Assert.True(e5b.Value.Message.CrcValid);
        Assert.Null(e5b.Value.Message.OsnmaHkrootHex);
        Assert.Null(e5b.Value.Message.OsnmaMackHex);
        Assert.StartsWith("$GALE5,GAL_E5B,11,5,", e5b.Value.GalinavSentence);
        Assert.True(NmeaParser.VerifyChecksum(e5b.Value.GalinavSentence));
        Assert.Equal("[UBX-RXM-SFRBX] E11 GAL_E5B WT 5 CRC OK OSNMA --", UbxF9pStream.FormatSfrbxTerminalLine(e5b.Value.Message));

        // Unsupported Galileo signals (E5a-I=3, E5a-Q=4, E5b-Q=6) and non-8 word counts are rejected
        Assert.Null(UbxF9pStream.TryDecodeGalileoSfrbx(BuildSfrbx(sigId: 3)));
        Assert.Null(UbxF9pStream.TryDecodeGalileoSfrbx(BuildSfrbx(sigId: 4)));
        Assert.Null(UbxF9pStream.TryDecodeGalileoSfrbx(BuildSfrbx(sigId: 6)));
        Assert.Null(UbxF9pStream.TryDecodeGalileoSfrbx(BuildSfrbx(sigId: 1, numWords: 6)));
        Assert.Null(UbxF9pStream.TryDecodeGalileoSfrbx(BuildSfrbx(sigId: 1, numWords: 10)));
    }
}
