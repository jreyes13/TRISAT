package com.example.myapplication.data.gnss.osnma

import java.math.BigInteger
import java.security.GeneralSecurityException
import java.security.KeyFactory
import java.security.MessageDigest
import java.security.Signature
import java.security.interfaces.ECPublicKey
import java.security.spec.ECFieldFp
import java.security.spec.ECParameterSpec
import java.security.spec.ECPoint
import java.security.spec.ECPublicKeySpec
import java.security.spec.EllipticCurve
import java.security.spec.X509EncodedKeySpec
import javax.crypto.Mac
import javax.crypto.spec.SecretKeySpec

/** MSB-first bit access over byte arrays. */
internal object OsnmaBits {
    fun get(data: ByteArray, index: Int): Int = (data[index ushr 3].toInt() ushr (7 - (index and 7))) and 1

    /** Reads up to 64 bits as an unsigned value. */
    fun read(data: ByteArray, offset: Int, length: Int): Long {
        var value = 0L
        for (i in 0 until length) value = (value shl 1) or get(data, offset + i).toLong()
        return value
    }

    /** Reads a two's complement value of [length] < 64 bits. */
    fun readSigned(data: ByteArray, offset: Int, length: Int): Long {
        val shift = 64 - length
        return (read(data, offset, length) shl shift) shr shift
    }

    /** Copies [length] bits starting at [srcOffset] into a new, zero-padded array. */
    fun slice(src: ByteArray, srcOffset: Int, length: Int): ByteArray {
        val w = OsnmaBitWriter()
        w.writeBits(src, srcOffset, length)
        return w.toByteArray()
    }
}

/** Appends bits MSB first; the output is zero-padded to a byte boundary. */
internal class OsnmaBitWriter {
    private var bytes = ByteArray(128)
    private var bitCount = 0

    fun write(value: Long, bits: Int) {
        for (i in bits - 1 downTo 0) writeBit(((value ushr i) and 1L).toInt())
    }

    fun writeBits(src: ByteArray, fromBit: Int, length: Int) {
        for (i in 0 until length) writeBit(OsnmaBits.get(src, fromBit + i))
    }

    fun toByteArray(): ByteArray = bytes.copyOf((bitCount + 7) / 8)

    private fun writeBit(bit: Int) {
        val idx = bitCount ushr 3
        if (idx == bytes.size) bytes = bytes.copyOf(bytes.size * 2)
        if (bit != 0) bytes[idx] = (bytes[idx].toInt() or (0x80 ushr (bitCount and 7))).toByte()
        bitCount++
    }
}

internal object OsnmaHex {
    private const val DIGITS = "0123456789ABCDEF"

    fun decode(hex: String): ByteArray? {
        val clean = hex.filterNot { it.isWhitespace() }
        if (clean.length % 2 != 0) return null
        val out = ByteArray(clean.length / 2)
        for (i in out.indices) {
            val hi = Character.digit(clean[i * 2], 16)
            val lo = Character.digit(clean[i * 2 + 1], 16)
            if (hi < 0 || lo < 0) return null
            out[i] = ((hi shl 4) or lo).toByte()
        }
        return out
    }

    fun encode(bytes: ByteArray): String {
        val sb = StringBuilder(bytes.size * 2)
        for (b in bytes) {
            sb.append(DIGITS[(b.toInt() ushr 4) and 0x0F]).append(DIGITS[b.toInt() and 0x0F])
        }
        return sb.toString()
    }
}

internal object OsnmaCrypto {
    fun sha256(vararg parts: ByteArray): ByteArray {
        val md = MessageDigest.getInstance("SHA-256")
        parts.forEach { md.update(it) }
        return md.digest()
    }

    fun hmacSha256(key: ByteArray, message: ByteArray): ByteArray =
        Mac.getInstance("HmacSHA256").run {
            init(SecretKeySpec(key, "HmacSHA256"))
            doFinal(message)
        }
}

/**
 * NIST P-256 public keys and ECDSA/SHA-256 verification. The platform provider does the signature
 * arithmetic; this only converts formats (SEC1 compressed points, raw r||s signatures).
 */
internal object P256 {
    private val p = BigInteger("FFFFFFFF00000001000000000000000000000000FFFFFFFFFFFFFFFFFFFFFFFF", 16)
    private val a = p - BigInteger.valueOf(3)
    private val b = BigInteger("5AC635D8AA3A93E7B3EBBD55769886BC651D06B0CC53B0F63BCE3C3E27D2604B", 16)
    private val g = ECPoint(
        BigInteger("6B17D1F2E12C4247F8BCE6E563A440F277037D812DEB33A0F4A13945D898C296", 16),
        BigInteger("4FE342E2FE1A7F9B8EE7EB4A7C0F9E162BCE33576B315ECECBB6406837BF51F5", 16)
    )
    private val n = BigInteger("FFFFFFFF00000000FFFFFFFFFFFFFFFFBCE6FAADA7179E84F3B9CAC2FC632551", 16)
    private val params = ECParameterSpec(EllipticCurve(ECFieldFp(p), a, b), g, n, 1)

    private fun rhs(x: BigInteger): BigInteger = (x.pow(3) + a * x + b).mod(p)

    private fun isOnCurve(x: BigInteger, y: BigInteger): Boolean =
        x.signum() >= 0 && y.signum() >= 0 && x < p && y < p && y.multiply(y).mod(p) == rhs(x)

    /** Decompresses a 33-byte SEC1 point; null when it is not on the curve. */
    fun publicKeyFromCompressed(point: ByteArray): ECPublicKey? {
        if (point.size != 33 || (point[0].toInt() != 2 && point[0].toInt() != 3)) return null
        val x = BigInteger(1, point.copyOfRange(1, 33))
        if (x >= p) return null
        // p = 3 mod 4, so a square root is rhs^((p+1)/4)
        var y = rhs(x).modPow((p + BigInteger.ONE).shiftRight(2), p)
        if (!isOnCurve(x, y)) return null
        if (y.testBit(0) != (point[0].toInt() == 3)) y = p - y
        return try {
            KeyFactory.getInstance("EC").generatePublic(ECPublicKeySpec(ECPoint(x, y), params)) as? ECPublicKey
        } catch (_: GeneralSecurityException) {
            null
        }
    }

    /** Compresses a 65-byte uncompressed SEC1 point after checking that it is on the curve. */
    fun compressUncompressed(point: ByteArray): ByteArray? {
        if (point.size != 65 || point[0].toInt() != 4) return null
        val x = BigInteger(1, point.copyOfRange(1, 33))
        val y = BigInteger(1, point.copyOfRange(33, 65))
        if (!isOnCurve(x, y)) return null
        return byteArrayOf(if (y.testBit(0)) 3 else 2) + point.copyOfRange(1, 33)
    }

    /** DER SubjectPublicKeyInfo to a compressed point; null unless the key is on P-256. */
    fun compressFromSpki(der: ByteArray): ByteArray? {
        val key = try {
            KeyFactory.getInstance("EC").generatePublic(X509EncodedKeySpec(der)) as? ECPublicKey
        } catch (_: GeneralSecurityException) {
            null
        } ?: return null
        val x = key.w.affineX
        val y = key.w.affineY
        if ((key.params.curve.field as? ECFieldFp)?.p != p || !isOnCurve(x, y)) return null
        return byteArrayOf(if (y.testBit(0)) 3 else 2) + toFixed32(x)
    }

    /** Verifies an ECDSA/SHA-256 signature given as 64 bytes r||s. */
    fun verify(compressedKey: ByteArray, message: ByteArray, signature: ByteArray): Boolean {
        if (signature.size != 64) return false
        val r = BigInteger(1, signature.copyOfRange(0, 32))
        val s = BigInteger(1, signature.copyOfRange(32, 64))
        if (r.signum() == 0 || s.signum() == 0 || r >= n || s >= n) return false
        val key = publicKeyFromCompressed(compressedKey) ?: return false
        return try {
            Signature.getInstance("SHA256withECDSA").run {
                initVerify(key)
                update(message)
                verify(derSignature(r, s))
            }
        } catch (_: GeneralSecurityException) {
            false
        }
    }

    private fun derSignature(r: BigInteger, s: BigInteger): ByteArray {
        fun integer(v: BigInteger): ByteArray {
            val bytes = v.toByteArray()
            return byteArrayOf(0x02, bytes.size.toByte()) + bytes
        }
        val body = integer(r) + integer(s)
        return byteArrayOf(0x30, body.size.toByte()) + body
    }

    private fun toFixed32(v: BigInteger): ByteArray {
        val raw = v.toByteArray()
        val out = ByteArray(32)
        val len = minOf(raw.size, 32)
        System.arraycopy(raw, raw.size - len, out, 32 - len, len)
        return out
    }
}

/** Strict enough base64 decoder: `java.util.Base64` needs API 26 and the app supports API 24. */
internal fun decodeBase64(text: String): ByteArray? {
    val alphabet = "ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789+/"
    val clean = text.filterNot { it.isWhitespace() }
    if (clean.isEmpty() || clean.length % 4 != 0) return null
    val data = clean.trimEnd('=')
    if (clean.length - data.length > 2) return null
    val out = ByteArray(data.length * 6 / 8)
    var acc = 0
    var bits = 0
    var o = 0
    for (c in data) {
        val v = alphabet.indexOf(c)
        if (v < 0) return null
        acc = ((acc shl 6) or v) and 0xFFFFFF
        bits += 6
        if (bits >= 8) {
            bits -= 8
            out[o++] = (acc ushr bits).toByte()
        }
    }
    return out
}
