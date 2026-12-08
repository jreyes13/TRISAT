using System;
using System.Buffers.Binary;
using System.Collections.Generic;
using Trisat.Core.Models;

namespace Trisat.Core.Parsers;

/// <summary>Decodes UBX-RXM-RAWX (class 0x02, id 0x15) multi-GNSS raw measurement epochs.</summary>
public static class UbxRawxParser
{
    public const byte MsgClass = 0x02;
    public const byte MsgId = 0x15;

    /// <summary>Parses a full checksum-validated UBX frame (sync, class, id, length, payload, checksum).</summary>
    public static RawxEpoch? TryParse(ReadOnlySpan<byte> ubxFrame, DateTimeOffset receivedUtc)
    {
        if (ubxFrame.Length < 8 || ubxFrame[0] != 0xB5 || ubxFrame[1] != 0x62 || ubxFrame[2] != MsgClass || ubxFrame[3] != MsgId)
            return null;
        int len = ubxFrame[4] | (ubxFrame[5] << 8);
        if (ubxFrame.Length < len + 8 || len < 16)
            return null;
        return TryParsePayload(ubxFrame.Slice(6, len), receivedUtc);
    }

    public static RawxEpoch? TryParsePayload(ReadOnlySpan<byte> p, DateTimeOffset receivedUtc)
    {
        if (p.Length < 16)
            return null;
        double rcvTow = BinaryPrimitives.ReadDoubleLittleEndian(p);
        int week = BinaryPrimitives.ReadUInt16LittleEndian(p[8..]);
        int leapS = (sbyte)p[10];
        int numMeas = p[11];
        byte recStat = p[12];
        if (p.Length < 16 + 32 * numMeas)
            return null;

        var list = new List<RawxMeasurement>(numMeas);
        for (int i = 0; i < numMeas; i++)
        {
            var m = p.Slice(16 + 32 * i, 32);
            double pr = BinaryPrimitives.ReadDoubleLittleEndian(m);
            double cp = BinaryPrimitives.ReadDoubleLittleEndian(m[8..]);
            float dop = BinaryPrimitives.ReadSingleLittleEndian(m[16..]);
            int prStdevExp = m[27] & 0x0F;
            byte trk = m[30];
            list.Add(new RawxMeasurement(
                GnssId: m[20],
                SvId: m[21],
                SigId: m[22],
                PseudorangeM: pr,
                CarrierPhaseCycles: cp,
                DopplerHz: dop,
                CnoDbHz: m[26],
                PseudorangeStdevM: 0.01 * Math.Pow(2, prStdevExp),
                PseudorangeValid: (trk & 0x01) != 0));
        }

        return new RawxEpoch(rcvTow, week, leapS, (recStat & 0x01) != 0, list, receivedUtc);
    }
}
