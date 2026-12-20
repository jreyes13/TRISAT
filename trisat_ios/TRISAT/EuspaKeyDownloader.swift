import Foundation

/// Downloads the EUSPA OSNMA Merkle Tree and Public Key XML files from the TRISAT website mirror.
///
/// The mirror is a convenience, never a trust anchor: the downloaded files are accepted only if the Public Key
/// verifies as a leaf of the Merkle tree AND that tree's root equals the root compiled into this app
/// (`pinnedMerkleRootHex`). When EUSPA publishes a new Merkle tree the root changes, the download is refused,
/// and the new files must be loaded by hand from the GSC website (or the app updated with the new root).
enum EuspaKeyDownloader {
    static let mirrorBase = URL(string: "https://trisat.jreyes13.net/downloads/euspa/")!

    /// Galileo OSNMA Merkle tree root published by EUSPA on 2025-12-10 (PKID 2 tree).
    static let pinnedMerkleRootHex = "832E15EDE55655EAC6E399A539477B7C034CCE24C3C93FFC904ACD9BF842F04E"

    struct Manifest: Decodable {
        let merkleTree: String
        let publicKey: String
    }

    struct DownloadedFiles {
        let merkleTreeXml: Data
        let publicKeyXml: Data
        let anchors: EuspaTrustAnchors
    }

    enum DownloadError: LocalizedError {
        case http(String, Int)
        case badFileName(String)
        case notVerified
        case rootMismatch(String)

        var errorDescription: String? {
            switch self {
            case .http(let name, let code):
                return "Download of \(name) failed (HTTP \(code))."
            case .badFileName(let name):
                return "Unexpected file name in the mirror manifest: \(name)."
            case .notVerified:
                return "The Public Key does not verify against the downloaded Merkle tree. Files refused."
            case .rootMismatch(let root):
                return "The mirror's Merkle root (\(root.prefix(12))...) differs from the root built into this app. The Merkle tree may have been renewed: load the new XML files by hand from the GSC website."
            }
        }
    }

    static func fetch() async throws -> DownloadedFiles {
        let manifestData = try await get("manifest.json")
        let manifest = try JSONDecoder().decode(Manifest.self, from: manifestData)
        for name in [manifest.merkleTree, manifest.publicKey] {
            guard name.range(of: #"^[A-Za-z0-9_.-]+\.xml$"#, options: .regularExpression) != nil else {
                throw DownloadError.badFileName(name)
            }
        }

        let merkle = try await get(manifest.merkleTree)
        let publicKey = try await get(manifest.publicKey)

        let anchors = try EuspaOsnmaXmlLoader.load(merkleTreeXml: merkle, publicKeyXml: publicKey)
        guard anchors.merkleVerified else { throw DownloadError.notVerified }
        let root = (anchors.merkleRootHex ?? "").uppercased()
        guard root == pinnedMerkleRootHex else { throw DownloadError.rootMismatch(root) }

        return DownloadedFiles(merkleTreeXml: merkle, publicKeyXml: publicKey, anchors: anchors)
    }

    private static func get(_ name: String) async throws -> Data {
        let request = URLRequest(
            url: mirrorBase.appendingPathComponent(name),
            cachePolicy: .reloadIgnoringLocalCacheData,
            timeoutInterval: 20)
        let (data, response) = try await URLSession.shared.data(for: request)
        let status = (response as? HTTPURLResponse)?.statusCode ?? -1
        guard status == 200 else { throw DownloadError.http(name, status) }
        return data
    }
}
