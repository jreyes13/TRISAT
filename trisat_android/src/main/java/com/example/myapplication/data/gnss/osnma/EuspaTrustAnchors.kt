package com.example.myapplication.data.gnss.osnma

import org.json.JSONObject
import org.xml.sax.Attributes
import org.xml.sax.InputSource
import org.xml.sax.helpers.DefaultHandler
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
import java.io.StringReader
import java.net.HttpURLConnection
import java.net.URL
import java.util.Locale
import javax.xml.parsers.SAXParserFactory

// EUSPA Galileo OSNMA trust anchors (Merkle Tree XML and Public Key XML from the Galileo Service Centre).
// Port of trisat_ios/TRISAT/EuspaTrustAnchors.swift and EuspaKeyDownloader.swift. These local files are the only
// trust anchor: a remote Assisted OSNMA server never is (AGENTS.md rule 3).

data class EuspaTrustAnchors(
    val merkleRootHex: String?,
    val publicKeyId: Int,
    val publicKeyType: String,
    val publicKeyCompressedHex: String,
    /** True when the public key was checked as a leaf of the Merkle tree from the Merkle Tree file. */
    val merkleVerified: Boolean
) {
    val summary: String
        get() {
            val root = merkleRootHex?.let { "Merkle root ${it.take(12)}..." } ?: "no Merkle tree"
            return "PKID $publicKeyId · $publicKeyType · $root" + if (merkleVerified) " · key verified in tree" else ""
        }
}

class EuspaKeyException(message: String) : Exception(message)

object EuspaOsnmaXmlLoader {

    internal data class MerkleTree(
        val rootHex: String,
        /** (level, index) to the SHA-256 node value in hex; level 0 holds the leaves. */
        val nodes: Map<Pair<Int, Int>, String>,
        val rootLevel: Int,
        val embeddedPublicKey: PublicKeyInfo?
    )

    internal data class PublicKeyInfo(
        val publicKeyId: Int,
        val publicKeyType: String,
        val compressedHex: String,
        val leafIndex: Int?
    )

    /** The Merkle Tree file lists `<TreeNode>` elements; the Public Key file does not. */
    fun isMerkleTreeFile(data: ByteArray): Boolean = String(data, Charsets.UTF_8).contains("TreeNode")

    /**
     * Loads the anchors. With a Merkle Tree file, the public key (from the Public Key file, or the one
     * embedded in the Merkle Tree file) must be a verified leaf of that tree, otherwise this throws.
     */
    fun load(merkleTreeXml: ByteArray?, publicKeyXml: ByteArray?): EuspaTrustAnchors {
        val tree = merkleTreeXml?.let { parseMerkleTree(it) }
        val key = publicKeyXml?.let { parsePublicKeyFile(it) }
            ?: tree?.embeddedPublicKey
            ?: throw EuspaKeyException("No EUSPA public key found: load the Public Key XML (or a Merkle Tree XML that embeds it).")

        var verified = false
        if (tree != null && tree.nodes.size > 1 && key.leafIndex != null) {
            if (!verifyPublicKeyInMerkleTree(tree, key)) {
                throw EuspaKeyException(
                    "Public Key PKID=${key.publicKeyId} is not a leaf of the Merkle Tree " +
                        "(root ${tree.rootHex.take(12)}...): wrong or mismatched files."
                )
            }
            verified = true
        }
        return EuspaTrustAnchors(tree?.rootHex, key.publicKeyId, key.publicKeyType, key.compressedHex, verified)
    }

    internal fun parseMerkleTree(data: ByteArray): MerkleTree {
        val all = XmlNode.parse(data, "Merkle Tree").selfAndDescendants()

        // <TreeNode><j>level</j><i>index</i><x_ji>HEX</x_ji></TreeNode>: j = level from the leaves (0) to the root
        var rootHex: String? = null
        var maxLevel = -1
        val nodes = HashMap<Pair<Int, Int>, String>()
        for (node in all.filter { it.named("TreeNode") }) {
            val hex = cleanHex((node.child("x_ji") ?: node.child("value"))?.text ?: continue)
            if (hex.length != 64) continue
            val level = node.child("j")?.int()
            val index = node.child("i")?.int()
            if (level != null && index != null) {
                nodes[level to index] = hex
                if (level > maxLevel || (level == maxLevel && index == 0)) {
                    maxLevel = level
                    rootHex = hex
                }
            } else if (rootHex == null) {
                rootHex = hex
            }
        }

        // N leaves => root at level log2(N)
        all.firstOrNull { it.name == "N" }?.int()?.takeIf { it > 1 && Integer.bitCount(it) == 1 }?.let { leaves ->
            val level = Integer.numberOfTrailingZeros(leaves)
            nodes[level to 0]?.let {
                rootHex = it
                maxLevel = level
            }
        }
        if (rootHex == null) {
            rootHex = all.firstOrNull { it.named("MerkleRoot") || it.named("Root") || it.named("x_4_0") }
                ?.let { cleanHex(it.text) }?.takeIf { it.length == 64 }
        }
        val finalRoot = rootHex ?: throw EuspaKeyException("No 256-bit Merkle root found in the Merkle Tree file.")

        val embedded = all.firstOrNull { it.named("PublicKey") && it.child("point") != null }?.let {
            try {
                parsePublicKeyElement(it)
            } catch (_: EuspaKeyException) {
                null
            }
        }
        return MerkleTree(finalRoot, nodes, maxOf(maxLevel, 0), embedded)
    }

    internal fun parsePublicKeyFile(data: ByteArray): PublicKeyInfo {
        val root = XmlNode.parse(data, "Public Key")
        return parsePublicKeyElement(root.selfAndDescendants().firstOrNull { it.named("PublicKey") } ?: root)
    }

    /** m_i = NPKT (4b) || NPKID (4b) || NPK; x_0,i = SHA-256(m_i); x_j+1,k = SHA-256(x_j,2k || x_j,2k+1). */
    internal fun verifyPublicKeyInMerkleTree(tree: MerkleTree, key: PublicKeyInfo): Boolean {
        val npk = OsnmaHex.decode(key.compressedHex) ?: return false
        var idx = key.leafIndex ?: return false
        if (tree.rootLevel <= 0) return false
        val npkt = if (key.publicKeyType.uppercase(Locale.US).contains("P-521")) 3 else 1
        var cur = OsnmaCrypto.sha256(byteArrayOf(((npkt shl 4) or (key.publicKeyId and 0x0F)).toByte()), npk)
        for (level in 0 until tree.rootLevel) {
            val sibling = tree.nodes[level to (idx xor 1)]?.let { OsnmaHex.decode(it) } ?: return false
            cur = if (idx and 1 == 0) OsnmaCrypto.sha256(cur, sibling) else OsnmaCrypto.sha256(sibling, cur)
            idx = idx shr 1
        }
        return OsnmaHex.encode(cur) == tree.rootHex
    }

    private fun parsePublicKeyElement(scope: XmlNode): PublicKeyInfo {
        val all = scope.selfAndDescendants()
        val point = all.firstOrNull {
            it.named("point") || it.named("NPK") || it.named("PublicKeyValue") || it.named("Key")
        } ?: throw EuspaKeyException("No public key material (<point> or <NPK>) in the EUSPA XML file.")
        val type = all.firstOrNull { it.named("PKType") || it.named("PublicKeyType") }?.text?.trim()
        return PublicKeyInfo(
            publicKeyId = all.firstOrNull { it.named("PKID") || it.named("PublicKeyId") }?.int() ?: 0,
            publicKeyType = if (type.isNullOrEmpty()) "ECDSA P-256/SHA-256" else type,
            compressedHex = normalizeToCompressedP256Hex(point.text.trim()),
            leafIndex = scope.children.firstOrNull { it.name == "i" }?.int()
        )
    }

    /** Accepts PEM, 33/65-byte SEC1 hex, or base64 (SEC1 or DER SubjectPublicKeyInfo); returns 33-byte SEC1 hex. */
    internal fun normalizeToCompressedP256Hex(raw: String): String {
        val bytes = if (raw.uppercase(Locale.US).contains("BEGIN PUBLIC KEY")) {
            decodeBase64(raw.lines().filterNot { it.contains("-----") }.joinToString(""))
        } else {
            OsnmaHex.decode(cleanHex(raw))?.takeIf { it.size == 33 || it.size == 65 } ?: decodeBase64(raw)
        } ?: throw EuspaKeyException(UNSUPPORTED_KEY)

        val compressed = when {
            bytes.size == 33 && bytes[0].toInt() in 2..3 -> bytes.takeIf { P256.publicKeyFromCompressed(it) != null }
            bytes.size == 65 && bytes[0].toInt() == 4 -> P256.compressUncompressed(bytes)
            else -> P256.compressFromSpki(bytes)
        } ?: throw EuspaKeyException(UNSUPPORTED_KEY)
        return OsnmaHex.encode(compressed)
    }

    private fun cleanHex(value: String): String =
        value.filterNot { it.isWhitespace() || it == ':' || it == '-' }.uppercase(Locale.US).removePrefix("0X")

    private const val UNSUPPORTED_KEY = "The EUSPA public key is not a valid NIST P-256 key in a supported encoding."
}

/** Minimal element tree built with SAX (available both on Android and in JVM unit tests). */
internal class XmlNode(val name: String) {
    private val textBuilder = StringBuilder()
    val children = ArrayList<XmlNode>()
    val text: String get() = textBuilder.toString()

    fun named(other: String): Boolean = name.equals(other, ignoreCase = true)
    fun child(other: String): XmlNode? = children.firstOrNull { it.named(other) }
    fun int(): Int? = text.trim().toIntOrNull()
    fun selfAndDescendants(): List<XmlNode> = listOf(this) + children.flatMap { it.selfAndDescendants() }

    companion object {
        fun parse(data: ByteArray, label: String): XmlNode {
            var root: XmlNode? = null
            val stack = ArrayDeque<XmlNode>()
            val handler = object : DefaultHandler() {
                override fun startElement(uri: String?, localName: String?, qName: String?, attributes: Attributes?) {
                    val node = XmlNode(if (localName.isNullOrEmpty()) qName.orEmpty().substringAfter(':') else localName)
                    val parent = stack.lastOrNull()
                    if (parent != null) parent.children.add(node) else root = node
                    stack.addLast(node)
                }

                override fun endElement(uri: String?, localName: String?, qName: String?) {
                    stack.removeLastOrNull()
                }

                override fun characters(ch: CharArray, start: Int, length: Int) {
                    stack.lastOrNull()?.textBuilder?.append(ch, start, length)
                }

                // Never fetch anything the document points to
                override fun resolveEntity(publicId: String?, systemId: String?) = InputSource(StringReader(""))
            }
            try {
                if (String(data, Charsets.UTF_8).contains("<!DOCTYPE", ignoreCase = true)) {
                    throw EuspaKeyException("The $label file contains a DOCTYPE, which EUSPA files never do.")
                }
                val factory = SAXParserFactory.newInstance().apply { isNamespaceAware = true }
                factory.newSAXParser().parse(ByteArrayInputStream(data), handler)
            } catch (e: EuspaKeyException) {
                throw e
            } catch (_: Exception) {
                throw EuspaKeyException("The $label file is not valid XML.")
            }
            return root ?: throw EuspaKeyException("The $label file is not valid XML.")
        }
    }
}

/** Keeps the last EUSPA XML files that loaded successfully, so the anchors are restored at startup. */
class EuspaKeyFileStore(private val directory: File) {
    private val merkleFile get() = File(directory, "euspa_merkle_tree.xml")
    private val publicKeyFile get() = File(directory, "euspa_public_key.xml")
    private val dsmKrootFile get() = File(directory, "dsm_kroot.bin")

    fun save(merkleTreeXml: ByteArray?, publicKeyXml: ByteArray?) {
        directory.mkdirs()
        write(merkleFile, merkleTreeXml)
        write(publicKeyFile, publicKeyXml)
    }

    /** Last verified DSM-KROOT, for a faster next start. Not a trust anchor: it is verified again when loaded. */
    var dsmKroot: ByteArray?
        get() = read(dsmKrootFile)
        set(value) = try {
            directory.mkdirs()
            write(dsmKrootFile, value)
        } catch (_: IOException) {
            // Only the faster start is lost
        }

    /** Returns (Merkle Tree XML, Public Key XML). */
    fun load(): Pair<ByteArray?, ByteArray?> = read(merkleFile) to read(publicKeyFile)

    fun clear() {
        merkleFile.delete()
        publicKeyFile.delete()
        dsmKrootFile.delete()
    }

    private fun write(file: File, data: ByteArray?) {
        if (data == null) {
            file.delete()
            return
        }
        val temp = File(file.path + ".tmp")
        temp.writeBytes(data)
        if (!temp.renameTo(file)) throw IOException("Could not store ${file.name}")
    }

    private fun read(file: File): ByteArray? = try {
        if (file.isFile) file.readBytes() else null
    } catch (_: IOException) {
        null
    }
}

/**
 * Downloads the EUSPA Merkle Tree and Public Key XML files from the TRISAT website mirror.
 *
 * The mirror is a convenience, never a trust anchor: the files are accepted only if the Public Key is a
 * verified leaf of the Merkle tree AND the tree's root equals the root compiled into this app. When EUSPA
 * renews the tree the download is refused and the new files must be loaded by hand from the GSC website.
 */
object EuspaKeyDownloader {
    private const val MIRROR_BASE = "https://trisat.jreyes13.net/downloads/euspa/"
    private const val TIMEOUT_MS = 20_000
    const val MAX_FILE_BYTES = 1 shl 20
    private val FILE_NAME = Regex("^[A-Za-z0-9_.-]+\\.xml$")

    /** Galileo OSNMA Merkle tree root published by EUSPA on 2025-12-10 (PKID 2 tree). */
    const val PINNED_MERKLE_ROOT_HEX = "832E15EDE55655EAC6E399A539477B7C034CCE24C3C93FFC904ACD9BF842F04E"

    class DownloadedFiles(val merkleTreeXml: ByteArray, val publicKeyXml: ByteArray)

    /** Blocking: call it from an IO thread. */
    fun fetch(): DownloadedFiles {
        val manifest = JSONObject(String(get("manifest.json"), Charsets.UTF_8))
        val names = listOf(manifest.getString("merkleTree"), manifest.getString("publicKey"))
        names.firstOrNull { !FILE_NAME.matches(it) }?.let {
            throw EuspaKeyException("Unexpected file name in the mirror manifest: $it.")
        }
        val files = DownloadedFiles(get(names[0]), get(names[1]))
        checkAgainstPinnedRoot(EuspaOsnmaXmlLoader.load(files.merkleTreeXml, files.publicKeyXml))
        return files
    }

    internal fun checkAgainstPinnedRoot(anchors: EuspaTrustAnchors) {
        if (!anchors.merkleVerified) {
            throw EuspaKeyException("The Public Key does not verify against the downloaded Merkle tree. Files refused.")
        }
        if (anchors.merkleRootHex != PINNED_MERKLE_ROOT_HEX) {
            throw EuspaKeyException(
                "The mirror's Merkle root (${anchors.merkleRootHex?.take(12)}...) differs from the root built into " +
                    "this app. EUSPA may have renewed the tree: load the new XML files by hand from the GSC website."
            )
        }
    }

    private fun get(name: String): ByteArray {
        val conn = URL(MIRROR_BASE + name).openConnection() as HttpURLConnection
        conn.connectTimeout = TIMEOUT_MS
        conn.readTimeout = TIMEOUT_MS
        conn.useCaches = false
        conn.setRequestProperty("User-Agent", "TRISAT-Android")
        try {
            if (conn.responseCode != 200) throw EuspaKeyException("Download of $name failed (HTTP ${conn.responseCode}).")
            return conn.inputStream.use { readLimited(it) }
        } finally {
            conn.disconnect()
        }
    }

    /** Reads a stream, refusing anything larger than an EUSPA file can reasonably be. */
    fun readLimited(input: java.io.InputStream): ByteArray {
        val out = ByteArrayOutputStream()
        val buffer = ByteArray(8192)
        while (true) {
            val n = input.read(buffer)
            if (n < 0) return out.toByteArray()
            out.write(buffer, 0, n)
            if (out.size() > MAX_FILE_BYTES) throw EuspaKeyException("The file is too large to be an EUSPA key file.")
        }
    }
}
