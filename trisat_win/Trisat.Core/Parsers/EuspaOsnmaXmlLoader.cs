using System.Numerics;
using System.Security.Cryptography;
using System.Xml.Linq;
using Trisat.Core.Models;

namespace Trisat.Core.Parsers;

/// <summary>
/// Parses official public EUSPA Galileo Service Centre (GSC) OSNMA XML files
/// (Merkle Tree XML and Public Key XML per Galileo OSNMA IDD ICD).
/// Zero third-party dependencies — uses built-in System.Xml.Linq & System.Security.Cryptography.
/// </summary>
public static class EuspaOsnmaXmlLoader
{
    public sealed record LoadedMerkleTree(
        string RootHex,
        string? HashFunction,
        int NodeCount,
        IReadOnlyDictionary<(int Level, int Index), string>? Nodes = null,
        int RootLevel = 0,
        LoadedPublicKey? EmbeddedPublicKey = null);

    /// <param name="MerkleLeafIndex">Leaf index i of the key in the Merkle tree (EUSPA &lt;PublicKey&gt;&lt;i&gt;), if given.</param>
    public sealed record LoadedPublicKey(
        int PublicKeyId,
        string PublicKeyType,
        string CompressedHex,
        int? MerkleLeafIndex = null);

    public static LoadedMerkleTree LoadMerkleTreeFromFile(string xmlPath)
        => ParseMerkleTreeXml(File.ReadAllText(xmlPath));

    public static LoadedPublicKey LoadPublicKeyFromFile(string xmlPath)
        => ParsePublicKeyXml(File.ReadAllText(xmlPath));

    public static LoadedMerkleTree ParseMerkleTreeXml(string xmlContent)
    {
        var doc = XDocument.Parse(xmlContent);
        var elements = doc.Descendants().ToList();

        // Standard EUSPA format: <TreeNode><j>level</j><i>index</i><x_ji>HEX</x_ji></TreeNode>
        // (node x_{j,i}: j = level from the leaves (0) to the root (log2 N), i = index within the level).
        // The file lists the root x_{4,0} and the authentication path of its public key.
        string? rootHex = null;
        int maxLevel = -1;
        int nodeCount = 0;
        var nodes = new Dictionary<(int Level, int Index), string>();

        foreach (var node in elements.Where(e => e.Name.LocalName.Equals("TreeNode", StringComparison.OrdinalIgnoreCase)))
        {
            nodeCount++;
            var iStr = node.Elements().FirstOrDefault(e => e.Name.LocalName.Equals("i", StringComparison.OrdinalIgnoreCase))?.Value;
            var jStr = node.Elements().FirstOrDefault(e => e.Name.LocalName.Equals("j", StringComparison.OrdinalIgnoreCase))?.Value;
            var valElem = node.Elements().FirstOrDefault(e =>
                e.Name.LocalName.Equals("x_ji", StringComparison.OrdinalIgnoreCase) ||
                e.Name.LocalName.Equals("value", StringComparison.OrdinalIgnoreCase));

            if (valElem is null) continue;
            var cleaned = CleanHex(valElem.Value);
            if (cleaned.Length != 64) continue;

            if (int.TryParse(jStr, out int level) && int.TryParse(iStr, out int index))
            {
                nodes[(level, index)] = cleaned;
                if (level > maxLevel || (level == maxLevel && index == 0))
                {
                    maxLevel = level;
                    rootHex = cleaned;
                }
            }
            else if (rootHex is null)
            {
                rootHex = cleaned;
            }
        }

        // N leaves => root at level log2(N)
        var nStr = elements.FirstOrDefault(e => e.Name.LocalName.Equals("N", StringComparison.Ordinal))?.Value;
        if (int.TryParse(nStr, out int leafCount) && leafCount > 1 && BitOperations.IsPow2(leafCount))
        {
            int rootLevel = BitOperations.Log2((uint)leafCount);
            if (nodes.TryGetValue((rootLevel, 0), out var declaredRoot))
            {
                rootHex = declaredRoot;
                maxLevel = rootLevel;
            }
        }

        // Alternative flat XML tags: <MerkleRoot>, <Root>, <x_4_0>
        if (rootHex is null)
        {
            var direct = elements.FirstOrDefault(e =>
                e.Name.LocalName.Equals("MerkleRoot", StringComparison.OrdinalIgnoreCase) ||
                e.Name.LocalName.Equals("Root", StringComparison.OrdinalIgnoreCase) ||
                e.Name.LocalName.Equals("x_4_0", StringComparison.OrdinalIgnoreCase));
            if (direct is not null)
            {
                var cleaned = CleanHex(direct.Value);
                if (cleaned.Length == 64)
                    rootHex = cleaned;
            }
        }

        if (string.IsNullOrEmpty(rootHex))
            throw new FormatException("Could not locate a valid 256-bit (64 hex char) Merkle Root in the EUSPA XML file.");

        var hashFn = elements
            .FirstOrDefault(e => e.Name.LocalName.Equals("HashFunction", StringComparison.OrdinalIgnoreCase))
            ?.Value?.Trim();

        // The EUSPA Merkle Tree file also embeds the public key it authenticates
        LoadedPublicKey? embedded = null;
        var embeddedPk = elements.FirstOrDefault(e =>
            e.Name.LocalName.Equals("PublicKey", StringComparison.OrdinalIgnoreCase) &&
            e.Elements().Any(c => c.Name.LocalName.Equals("point", StringComparison.OrdinalIgnoreCase)));
        if (embeddedPk is not null)
        {
            try { embedded = ParsePublicKeyElement(embeddedPk); }
            catch (FormatException) { /* optional */ }
        }

        return new LoadedMerkleTree(rootHex, hashFn, Math.Max(nodeCount, 1), nodes, Math.Max(maxLevel, 0), embedded);
    }

    /// <summary>
    /// Verifies that a public key is a leaf of the Merkle tree (OSNMA SIS ICD v1.1 Section 6.2):
    /// m_i = NPKT (4b) || NPKID (4b) || NPK, x_{0,i} = SHA-256(m_i), x_{j+1,k} = SHA-256(x_{j,2k} || x_{j,2k+1}),
    /// using the authentication path nodes listed in the Merkle Tree file.
    /// </summary>
    public static bool VerifyPublicKeyInMerkleTree(LoadedMerkleTree tree, LoadedPublicKey publicKey)
    {
        if (tree.Nodes is null || publicKey.MerkleLeafIndex is not int leafIndex || tree.RootLevel <= 0)
            return false;

        int npkt = publicKey.PublicKeyType.Contains("P-521", StringComparison.OrdinalIgnoreCase) ? 3 : 1;
        var npk = Convert.FromHexString(publicKey.CompressedHex);
        byte[] leaf = [(byte)((npkt << 4) | (publicKey.PublicKeyId & 0x0F)), .. npk];

        byte[] cur = SHA256.HashData(leaf);
        int idx = leafIndex;
        for (int level = 0; level < tree.RootLevel; level++)
        {
            if (!tree.Nodes.TryGetValue((level, idx ^ 1), out var siblingHex))
                return false;
            var sibling = Convert.FromHexString(siblingHex);
            cur = (idx & 1) == 0 ? SHA256.HashData([.. cur, .. sibling]) : SHA256.HashData([.. sibling, .. cur]);
            idx >>= 1;
        }
        return string.Equals(Convert.ToHexString(cur), tree.RootHex, StringComparison.OrdinalIgnoreCase);
    }

    public static LoadedPublicKey ParsePublicKeyXml(string xmlContent)
    {
        var doc = XDocument.Parse(xmlContent);
        var scope = doc.Descendants().FirstOrDefault(e => e.Name.LocalName.Equals("PublicKey", StringComparison.OrdinalIgnoreCase))
                    ?? doc.Root!;
        return ParsePublicKeyElement(scope);
    }

    private static LoadedPublicKey ParsePublicKeyElement(XElement scope)
    {
        var elements = scope.DescendantsAndSelf().ToList();

        int? leafIndex = null;
        var iEl = scope.Elements().FirstOrDefault(e => e.Name.LocalName.Equals("i", StringComparison.Ordinal));
        if (iEl is not null && int.TryParse(iEl.Value.Trim(), out int li))
            leafIndex = li;

        int pkid = 0;
        var pkidEl = elements.FirstOrDefault(e =>
            e.Name.LocalName.Equals("PKID", StringComparison.OrdinalIgnoreCase) ||
            e.Name.LocalName.Equals("PublicKeyId", StringComparison.OrdinalIgnoreCase));
        if (pkidEl is not null)
            int.TryParse(pkidEl.Value.Trim(), out pkid);

        string pkType = elements
            .FirstOrDefault(e =>
                e.Name.LocalName.Equals("PKType", StringComparison.OrdinalIgnoreCase) ||
                e.Name.LocalName.Equals("PublicKeyType", StringComparison.OrdinalIgnoreCase))
            ?.Value?.Trim() ?? "ECDSA P-256/SHA-256";

        var pointEl = elements.FirstOrDefault(e =>
            e.Name.LocalName.Equals("point", StringComparison.OrdinalIgnoreCase) ||
            e.Name.LocalName.Equals("NPK", StringComparison.OrdinalIgnoreCase) ||
            e.Name.LocalName.Equals("PublicKeyValue", StringComparison.OrdinalIgnoreCase) ||
            e.Name.LocalName.Equals("Key", StringComparison.OrdinalIgnoreCase));

        if (pointEl is null)
            throw new FormatException("Could not locate public key material (<point> or <NPK>) in the EUSPA XML file.");

        string rawValue = pointEl.Value.Trim();
        string compressedHex = NormalizeToCompressedP256Hex(rawValue);

        return new LoadedPublicKey(pkid, pkType, compressedHex, leafIndex);
    }

    /// <summary>
    /// Loads the trust anchors. When a Merkle Tree file is given, the public key (from the Public Key file, or the one
    /// embedded in the Merkle Tree file) must be a verified leaf of that tree, otherwise a FormatException is thrown.
    /// </summary>
    public static OsnmaAssistMaterial LoadAssistMaterialFromXmlFiles(string? merkleTreeXmlPath, string? publicKeyXmlPath)
    {
        string? merkleRoot = null;
        int? pkid = null;
        string? pkType = null;
        string? pkHex = null;

        LoadedMerkleTree? tree = null;
        if (!string.IsNullOrWhiteSpace(merkleTreeXmlPath) && File.Exists(merkleTreeXmlPath))
        {
            tree = LoadMerkleTreeFromFile(merkleTreeXmlPath);
            merkleRoot = tree.RootHex;
        }

        LoadedPublicKey? pk = null;
        if (!string.IsNullOrWhiteSpace(publicKeyXmlPath) && File.Exists(publicKeyXmlPath))
            pk = LoadPublicKeyFromFile(publicKeyXmlPath);
        pk ??= tree?.EmbeddedPublicKey;

        if (pk is not null)
        {
            if (tree is { Nodes.Count: > 1 } && pk.MerkleLeafIndex.HasValue && !VerifyPublicKeyInMerkleTree(tree, pk))
                throw new FormatException(
                    $"Public Key PKID={pk.PublicKeyId} is not a leaf of the Merkle Tree (root {tree.RootHex[..12]}...): wrong or mismatched files.");

            pkid = pk.PublicKeyId;
            pkType = pk.PublicKeyType;
            pkHex = pk.CompressedHex;
        }

        return new OsnmaAssistMaterial(
            MerkleRootHex: merkleRoot,
            PublicKeyId: pkid,
            PublicKeyType: pkType,
            PublicKeyCompressedHex: pkHex,
            Source: "EUSPA XML");
    }

    private static string NormalizeToCompressedP256Hex(string raw)
    {
        // 1. PEM SubjectPublicKeyInfo
        if (raw.Contains("BEGIN PUBLIC KEY", StringComparison.OrdinalIgnoreCase))
        {
            using var ecdsa = ECDsa.Create();
            ecdsa.ImportFromPem(raw);
            return CompressEcPoint(ecdsa.ExportParameters(false).Q);
        }

        // 2. Direct hex (33-byte SEC1 compressed OR 65-byte SEC1 uncompressed 04||X||Y)
        var hex = CleanHex(raw);
        if (hex.Length == 66 && (hex.StartsWith("02", StringComparison.Ordinal) || hex.StartsWith("03", StringComparison.Ordinal)))
            return hex;

        if (hex.Length == 130 && hex.StartsWith("04", StringComparison.Ordinal))
        {
            var bytes = Convert.FromHexString(hex);
            byte prefix = (bytes[64] & 1) == 0 ? (byte)0x02 : (byte)0x03;
            var compressed = new byte[33];
            compressed[0] = prefix;
            Buffer.BlockCopy(bytes, 1, compressed, 1, 32);
            return Convert.ToHexString(compressed);
        }

        // 3. Base64 (either raw 33/65-byte SEC1 or DER SubjectPublicKeyInfo)
        try
        {
            var b64Bytes = Convert.FromBase64String(raw);
            if (b64Bytes.Length == 33 && (b64Bytes[0] == 0x02 || b64Bytes[0] == 0x03))
                return Convert.ToHexString(b64Bytes);
            if (b64Bytes.Length == 65 && b64Bytes[0] == 0x04)
            {
                byte prefix = (b64Bytes[64] & 1) == 0 ? (byte)0x02 : (byte)0x03;
                var compressed = new byte[33];
                compressed[0] = prefix;
                Buffer.BlockCopy(b64Bytes, 1, compressed, 1, 32);
                return Convert.ToHexString(compressed);
            }

            using var ecdsa = ECDsa.Create();
            ecdsa.ImportSubjectPublicKeyInfo(b64Bytes, out _);
            return CompressEcPoint(ecdsa.ExportParameters(false).Q);
        }
        catch (Exception ex)
        {
            throw new FormatException($"Unsupported EUSPA public key encoding: {ex.Message}", ex);
        }
    }

    private static string CompressEcPoint(ECPoint q)
    {
        if (q.X is null || q.Y is null || q.X.Length != 32 || q.Y.Length == 0)
            throw new FormatException("Only NIST P-256 (32-byte coordinate) public keys are supported.");

        byte prefix = (q.Y[^1] & 1) == 0 ? (byte)0x02 : (byte)0x03;
        var compressed = new byte[33];
        compressed[0] = prefix;
        Buffer.BlockCopy(q.X, 0, compressed, 1, 32);
        return Convert.ToHexString(compressed);
    }

    private static string CleanHex(string value)
    {
        var chars = value.Where(c => !char.IsWhiteSpace(c) && c != ':' && c != '-').ToArray();
        var s = new string(chars).ToUpperInvariant();
        if (s.StartsWith("0X", StringComparison.Ordinal))
            s = s[2..];
        return s;
    }
}
