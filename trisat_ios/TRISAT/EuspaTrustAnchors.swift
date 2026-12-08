import Foundation
import CryptoKit

// EUSPA Galileo OSNMA trust anchors (Merkle Tree XML and Public Key XML from the Galileo Service Centre).
// Swift port of trisat_win/Trisat.Core/Parsers/EuspaOsnmaXmlLoader.cs. These local files are the only trust anchor:
// a remote Assisted OSNMA server never is (AGENTS.md rule 3).

struct EuspaTrustAnchors: Codable, Equatable {
    let merkleRootHex: String?
    let publicKeyId: Int
    let publicKeyType: String
    let publicKeyCompressedHex: String
    /// True when the public key was checked as a leaf of the Merkle tree from the Merkle Tree file.
    let merkleVerified: Bool

    var summary: String {
        let root = merkleRootHex.map { "Merkle root \($0.prefix(12))â€¦" } ?? "no Merkle tree"
        return "PKID \(publicKeyId) Â· \(publicKeyType) Â· \(root)\(merkleVerified ? " Â· key verified in tree" : "")"
    }
}

struct EuspaXmlError: LocalizedError {
    let message: String
    var errorDescription: String? { message }
}

enum EuspaOsnmaXmlLoader {
    /// Loads the anchors. With a Merkle Tree file, the public key (from the Public Key file, or the one embedded in the
    /// Merkle Tree file) must be a verified leaf of that tree, otherwise this throws.
    static func load(merkleTreeXml: Data?, publicKeyXml: Data?) throws -> EuspaTrustAnchors {
        var tree: MerkleTree? = nil
        if let data = merkleTreeXml {
            tree = try parseMerkleTree(data)
        }

        var pk: PublicKeyInfo? = nil
        if let data = publicKeyXml {
            guard let root = XmlTreeBuilder.parse(data) else { throw EuspaXmlError(message: "The Public Key file is not valid XML.") }
            let scope = root.selfAndDescendants().first { $0.named("PublicKey") } ?? root
            pk = try parsePublicKeyElement(scope)
        }
        if pk == nil { pk = tree?.embeddedPublicKey }
        guard let key = pk else {
            throw EuspaXmlError(message: "No EUSPA public key found: load the Public Key XML (or a Merkle Tree XML that embeds it).")
        }

        var verified = false
        if let t = tree, t.nodes.count > 1, key.leafIndex != nil {
            guard verifyPublicKeyInMerkleTree(t, key) else {
                throw EuspaXmlError(message: "Public Key PKID=\(key.publicKeyId) is not a leaf of the Merkle Tree (root \(t.rootHex.prefix(12))â€¦): wrong or mismatched files.")
            }
            verified = true
        }

        return EuspaTrustAnchors(
            merkleRootHex: tree?.rootHex,
            publicKeyId: key.publicKeyId,
            publicKeyType: key.publicKeyType,
            publicKeyCompressedHex: key.compressedHex,
            merkleVerified: verified)
    }

    // MARK: Merkle tree

    struct NodeKey: Hashable { let level: Int; let index: Int }

    struct MerkleTree {
        let rootHex: String
        let nodes: [NodeKey: String]
        let rootLevel: Int
        let embeddedPublicKey: PublicKeyInfo?
    }

    struct PublicKeyInfo {
        let publicKeyId: Int
        let publicKeyType: String
        let compressedHex: String
        let leafIndex: Int?
    }

    static func parseMerkleTree(_ data: Data) throws -> MerkleTree {
        guard let root = XmlTreeBuilder.parse(data) else { throw EuspaXmlError(message: "The Merkle Tree file is not valid XML.") }
        let all = root.selfAndDescendants()

        // <TreeNode><j>level</j><i>index</i><x_ji>HEX</x_ji></TreeNode>: j = level from the leaves (0) to the root
        var rootHex: String? = nil
        var maxLevel = -1
        var nodes: [NodeKey: String] = [:]
        for node in all where node.named("TreeNode") {
            guard let value = node.child("x_ji") ?? node.child("value") else { continue }
            let hex = cleanHex(value.text)
            guard hex.count == 64 else { continue }
            if let level = Int(node.child("j")?.text.trimmingCharacters(in: .whitespacesAndNewlines) ?? ""),
               let index = Int(node.child("i")?.text.trimmingCharacters(in: .whitespacesAndNewlines) ?? "") {
                nodes[NodeKey(level: level, index: index)] = hex
                if level > maxLevel || (level == maxLevel && index == 0) {
                    maxLevel = level
                    rootHex = hex
                }
            } else if rootHex == nil {
                rootHex = hex
            }
        }

        // N leaves => root at level log2(N)
        if let nText = all.first(where: { $0.name == "N" })?.text.trimmingCharacters(in: .whitespacesAndNewlines),
           let n = Int(nText), n > 1, n & (n - 1) == 0 {
            let level = Int.bitWidth - 1 - n.leadingZeroBitCount
            if let declared = nodes[NodeKey(level: level, index: 0)] {
                rootHex = declared
                maxLevel = level
            }
        }

        if rootHex == nil, let direct = all.first(where: { $0.named("MerkleRoot") || $0.named("Root") || $0.named("x_4_0") }) {
            let hex = cleanHex(direct.text)
            if hex.count == 64 { rootHex = hex }
        }
        guard let finalRoot = rootHex else {
            throw EuspaXmlError(message: "No 256-bit Merkle root found in the Merkle Tree file.")
        }

        var embedded: PublicKeyInfo? = nil
        if let pkElement = all.first(where: { $0.named("PublicKey") && $0.child("point") != nil }) {
            embedded = try? parsePublicKeyElement(pkElement)
        }
        return MerkleTree(rootHex: finalRoot, nodes: nodes, rootLevel: max(maxLevel, 0), embeddedPublicKey: embedded)
    }

    /// m_i = NPKT (4b) || NPKID (4b) || NPK; x_{0,i} = SHA-256(m_i); x_{j+1,k} = SHA-256(x_{j,2k} || x_{j,2k+1}).
    static func verifyPublicKeyInMerkleTree(_ tree: MerkleTree, _ key: PublicKeyInfo) -> Bool {
        guard let leafIndex = key.leafIndex, tree.rootLevel > 0, let npk = OsnmaHex.decode(key.compressedHex) else { return false }
        let npkt = key.publicKeyType.uppercased().contains("P-521") ? 3 : 1
        let leaf = [UInt8((npkt << 4) | (key.publicKeyId & 0x0F))] + npk
        var cur = Array(SHA256.hash(data: leaf))
        var idx = leafIndex
        for level in 0..<tree.rootLevel {
            guard let siblingHex = tree.nodes[NodeKey(level: level, index: idx ^ 1)],
                  let sibling = OsnmaHex.decode(siblingHex) else { return false }
            cur = (idx & 1) == 0 ? Array(SHA256.hash(data: cur + sibling)) : Array(SHA256.hash(data: sibling + cur))
            idx >>= 1
        }
        return OsnmaHex.encode(cur) == tree.rootHex.uppercased()
    }

    // MARK: Public key

    static func parsePublicKeyElement(_ scope: XmlElementNode) throws -> PublicKeyInfo {
        let all = scope.selfAndDescendants()
        let leafIndex = scope.children.first(where: { $0.name == "i" }).flatMap { Int($0.text.trimmingCharacters(in: .whitespacesAndNewlines)) }
        let pkid = all.first(where: { $0.named("PKID") || $0.named("PublicKeyId") })
            .flatMap { Int($0.text.trimmingCharacters(in: .whitespacesAndNewlines)) } ?? 0
        let pkType = all.first(where: { $0.named("PKType") || $0.named("PublicKeyType") })?
            .text.trimmingCharacters(in: .whitespacesAndNewlines) ?? "ECDSA P-256/SHA-256"
        guard let point = all.first(where: { $0.named("point") || $0.named("NPK") || $0.named("PublicKeyValue") || $0.named("Key") }) else {
            throw EuspaXmlError(message: "No public key material (<point> or <NPK>) in the EUSPA XML file.")
        }
        let compressed = try normalizeToCompressedP256Hex(point.text.trimmingCharacters(in: .whitespacesAndNewlines))
        return PublicKeyInfo(publicKeyId: pkid, publicKeyType: pkType.isEmpty ? "ECDSA P-256/SHA-256" : pkType,
                             compressedHex: compressed, leafIndex: leafIndex)
    }

    /// Accepts PEM, 33/65-byte SEC1 hex, or base64 (SEC1 or DER SubjectPublicKeyInfo); returns 33-byte SEC1 hex.
    static func normalizeToCompressedP256Hex(_ raw: String) throws -> String {
        if raw.uppercased().contains("BEGIN PUBLIC KEY") {
            guard let key = try? P256.Signing.PublicKey(pemRepresentation: raw) else {
                throw EuspaXmlError(message: "The PEM public key is not a NIST P-256 key.")
            }
            return OsnmaHex.encode(key.compressedRepresentation)
        }

        let hex = cleanHex(raw)
        if hex.count == 66, hex.hasPrefix("02") || hex.hasPrefix("03") {
            return try checked(hex)
        }
        if hex.count == 130, hex.hasPrefix("04"), let bytes = OsnmaHex.decode(hex) {
            return try checked(OsnmaHex.encode([UInt8((bytes[64] & 1) == 0 ? 2 : 3)] + Array(bytes[1..<33])))
        }

        let b64 = raw.filter { !$0.isWhitespace }
        if let data = Data(base64Encoded: b64) {
            let bytes = [UInt8](data)
            if bytes.count == 33, bytes[0] == 0x02 || bytes[0] == 0x03 {
                return try checked(OsnmaHex.encode(bytes))
            }
            if bytes.count == 65, bytes[0] == 0x04 {
                return try checked(OsnmaHex.encode([UInt8((bytes[64] & 1) == 0 ? 2 : 3)] + Array(bytes[1..<33])))
            }
            if let key = try? P256.Signing.PublicKey(derRepresentation: data) {
                return OsnmaHex.encode(key.compressedRepresentation)
            }
        }
        throw EuspaXmlError(message: "Unsupported EUSPA public key encoding (only NIST P-256 is supported).")
    }

    /// Confirms that the compressed point is on the P-256 curve.
    private static func checked(_ compressedHex: String) throws -> String {
        guard let bytes = OsnmaHex.decode(compressedHex),
              (try? P256.Signing.PublicKey(compressedRepresentation: bytes)) != nil else {
            throw EuspaXmlError(message: "The public key is not a valid P-256 point.")
        }
        return compressedHex.uppercased()
    }

    static func cleanHex(_ value: String) -> String {
        var s = String(value.filter { !$0.isWhitespace && $0 != ":" && $0 != "-" }).uppercased()
        if s.hasPrefix("0X") { s.removeFirst(2) }
        return s
    }
}

// MARK: - Persistence

/// Keeps a copy of the last EUSPA XML files that loaded successfully (Application Support/TRISAT), so the anchors are
/// restored at startup without picking the files again.
enum EuspaKeyFileStore {
    private static var directory: URL? {
        FileManager.default.urls(for: .applicationSupportDirectory, in: .userDomainMask).first?
            .appendingPathComponent("TRISAT", isDirectory: true)
    }

    private static var merkleUrl: URL? { directory?.appendingPathComponent("euspa_merkle_tree.xml") }
    private static var publicKeyUrl: URL? { directory?.appendingPathComponent("euspa_public_key.xml") }

    static func save(merkleTreeXml: Data?, publicKeyXml: Data?) {
        guard let dir = directory, let m = merkleUrl, let p = publicKeyUrl else { return }
        try? FileManager.default.createDirectory(at: dir, withIntermediateDirectories: true)
        if let data = merkleTreeXml { try? data.write(to: m, options: .atomic) } else { try? FileManager.default.removeItem(at: m) }
        if let data = publicKeyXml { try? data.write(to: p, options: .atomic) } else { try? FileManager.default.removeItem(at: p) }
    }

    static func loadSaved() -> (merkleTreeXml: Data?, publicKeyXml: Data?) {
        (merkleUrl.flatMap { try? Data(contentsOf: $0) }, publicKeyUrl.flatMap { try? Data(contentsOf: $0) })
    }

    static func clear() {
        if let m = merkleUrl { try? FileManager.default.removeItem(at: m) }
        if let p = publicKeyUrl { try? FileManager.default.removeItem(at: p) }
    }
}

// MARK: - Minimal XML tree

nonisolated final class XmlElementNode {
    let name: String
    var text = ""
    var children: [XmlElementNode] = []

    init(name: String) { self.name = name }

    func named(_ other: String) -> Bool { name.caseInsensitiveCompare(other) == .orderedSame }

    func child(_ other: String) -> XmlElementNode? { children.first { $0.named(other) } }

    func selfAndDescendants() -> [XmlElementNode] {
        var out: [XmlElementNode] = [self]
        for c in children { out.append(contentsOf: c.selfAndDescendants()) }
        return out
    }
}

nonisolated final class XmlTreeBuilder: NSObject, XMLParserDelegate {
    private var stack: [XmlElementNode] = []
    private var root: XmlElementNode?

    static func parse(_ data: Data) -> XmlElementNode? {
        let builder = XmlTreeBuilder()
        let parser = XMLParser(data: data)
        parser.shouldProcessNamespaces = true
        parser.delegate = builder
        return parser.parse() ? builder.root : nil
    }

    func parser(_ parser: XMLParser, didStartElement elementName: String, namespaceURI: String?,
                qualifiedName qName: String?, attributes attributeDict: [String: String] = [:]) {
        let node = XmlElementNode(name: elementName)
        if let parent = stack.last { parent.children.append(node) } else { root = node }
        stack.append(node)
    }

    func parser(_ parser: XMLParser, didEndElement elementName: String, namespaceURI: String?, qualifiedName qName: String?) {
        _ = stack.popLast()
    }

    func parser(_ parser: XMLParser, foundCharacters string: String) {
        stack.last?.text += string
    }
}
