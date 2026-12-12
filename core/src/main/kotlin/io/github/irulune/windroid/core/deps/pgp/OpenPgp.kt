package io.github.irulune.windroid.core.deps.pgp

import java.io.ByteArrayOutputStream
import java.math.BigInteger
import java.security.KeyFactory
import java.security.MessageDigest
import java.security.Signature
import java.security.spec.RSAPublicKeySpec
import java.util.Base64

class PgpException(message: String) : Exception(message)

/** An RSA public key taken from an OpenPGP key block. */
class PgpPublicKey(
    val keyId: Long,
    /** Upper-case hex of the 20-byte version 4 fingerprint. */
    val fingerprint: String,
    val modulus: BigInteger,
    val exponent: BigInteger,
)

class VerifiedDocument(
    /** The signed text with the clear-signing escapes removed. */
    val text: String,
    val signerFingerprint: String,
    val signedAtEpochSeconds: Long?,
)

internal class Packet(val tag: Int, val body: ByteArray)

private class Reader(private val data: ByteArray) {
    private var position = 0
    val remaining: Int get() = data.size - position

    fun u8(): Int {
        if (position >= data.size) throw PgpException("Unexpected end of OpenPGP data")
        return data[position++].toInt() and 0xff
    }

    fun u16(): Int = (u8() shl 8) or u8()

    fun u32(): Long = (u16().toLong() shl 16) or u16().toLong()

    fun bytes(count: Int): ByteArray {
        if (count < 0 || count > remaining) throw PgpException("Truncated OpenPGP data")
        val out = data.copyOfRange(position, position + count)
        position += count
        return out
    }

    fun mpi(): BigInteger {
        val bits = u16()
        return BigInteger(1, bytes((bits + 7) / 8))
    }
}

/** The small part of OpenPGP (RFC 4880) needed to check a clear-signed repository index. */
object OpenPgp {
    private const val TAG_SIGNATURE = 2
    private const val TAG_PUBLIC_KEY = 6
    private const val TAG_PUBLIC_SUBKEY = 14
    internal const val ALGORITHM_RSA = 1

    /** Reads the base64 body of an ASCII-armored block and ignores the checksum line. */
    fun dearmor(armored: String): ByteArray {
        val lines = armored.replace("\r\n", "\n").split('\n')
        val begin = lines.indexOfFirst { it.startsWith("-----BEGIN PGP") }
        if (begin < 0) throw PgpException("Not an armored OpenPGP block")
        var index = begin + 1
        while (index < lines.size && lines[index].isNotBlank()) index++ // armor headers
        val body = StringBuilder()
        index++
        while (index < lines.size) {
            val line = lines[index++].trim()
            if (line.startsWith("-----END")) break
            if (line.startsWith("=")) continue
            body.append(line)
        }
        return try {
            Base64.getDecoder().decode(body.toString())
        } catch (e: IllegalArgumentException) {
            throw PgpException("Corrupt armor: ${e.message}")
        }
    }

    internal fun readPackets(data: ByteArray): List<Packet> {
        val reader = Reader(data)
        val packets = ArrayList<Packet>()
        while (reader.remaining > 0) {
            val header = reader.u8()
            if (header and 0x80 == 0) throw PgpException("Malformed OpenPGP packet header")
            val tag: Int
            val length: Int
            if (header and 0x40 != 0) {
                tag = header and 0x3f
                val first = reader.u8()
                length = when {
                    first < 192 -> first
                    first < 224 -> ((first - 192) shl 8) + reader.u8() + 192
                    first == 255 -> reader.u32().toInt()
                    else -> throw PgpException("Partial-length packets are not supported")
                }
            } else {
                tag = (header shr 2) and 0x0f
                length = when (header and 3) {
                    0 -> reader.u8()
                    1 -> reader.u16()
                    2 -> reader.u32().toInt()
                    else -> throw PgpException("Indeterminate-length packets are not supported")
                }
            }
            packets.add(Packet(tag, reader.bytes(length)))
        }
        return packets
    }

    /** Returns every RSA public key (primary or subkey) in a binary key block. */
    fun parsePublicKeys(block: ByteArray): List<PgpPublicKey> =
        readPackets(block).filter { it.tag == TAG_PUBLIC_KEY || it.tag == TAG_PUBLIC_SUBKEY }
            .mapNotNull { parseKeyPacket(it.body) }

    private fun parseKeyPacket(body: ByteArray): PgpPublicKey? {
        val reader = Reader(body)
        if (reader.u8() != 4) return null
        reader.bytes(4) // creation time
        if (reader.u8() != ALGORITHM_RSA) return null
        val modulus = reader.mpi()
        val exponent = reader.mpi()
        val digest = MessageDigest.getInstance("SHA-1")
        digest.update(0x99.toByte())
        digest.update((body.size shr 8).toByte())
        digest.update(body.size.toByte())
        digest.update(body)
        val fingerprint = digest.digest()
        var keyId = 0L
        for (i in 12 until 20) keyId = (keyId shl 8) or (fingerprint[i].toLong() and 0xff)
        return PgpPublicKey(keyId, fingerprint.toHex(), modulus, exponent)
    }

    internal class ParsedSignature(
        val type: Int,
        val publicKeyAlgorithm: Int,
        val hashAlgorithm: Int,
        /** Version byte through the hashed subpackets: the start of the trailer that gets hashed. */
        val trailerPrefix: ByteArray,
        val issuerKeyId: Long?,
        val issuerFingerprint: String?,
        val createdAt: Long?,
        val value: BigInteger,
    )

    internal fun parseSignatureBlock(armored: String): ParsedSignature {
        val packet = readPackets(dearmor(armored)).firstOrNull { it.tag == TAG_SIGNATURE }
            ?: throw PgpException("No signature packet")
        return parseSignature(packet.body)
    }

    private fun parseSignature(body: ByteArray): ParsedSignature {
        val reader = Reader(body)
        val version = reader.u8()
        if (version != 4) throw PgpException("Unsupported signature version $version")
        val type = reader.u8()
        val algorithm = reader.u8()
        val hash = reader.u8()
        val hashedLength = reader.u16()
        val hashed = reader.bytes(hashedLength)
        val unhashed = reader.bytes(reader.u16())
        reader.bytes(2) // leading 16 bits of the digest, only a quick check
        val value = reader.mpi()

        var issuerKeyId: Long? = null
        var issuerFingerprint: String? = null
        var createdAt: Long? = null
        for (area in listOf(hashed, unhashed)) {
            forEachSubpacket(area) { subpacketType, data ->
                when (subpacketType) {
                    2 -> if (data.size == 4) createdAt = bigEndian(data)
                    16 -> if (data.size == 8) issuerKeyId = bigEndian(data)
                    33 -> if (data.size == 21 && data[0].toInt() == 4) {
                        issuerFingerprint = data.copyOfRange(1, 21).toHex()
                    }
                }
            }
        }
        val prefix = ByteArrayOutputStream().apply {
            write(4)
            write(type)
            write(algorithm)
            write(hash)
            write(hashedLength shr 8)
            write(hashedLength)
            write(hashed)
        }.toByteArray()
        return ParsedSignature(type, algorithm, hash, prefix, issuerKeyId, issuerFingerprint, createdAt, value)
    }

    private fun forEachSubpacket(area: ByteArray, action: (Int, ByteArray) -> Unit) {
        val reader = Reader(area)
        while (reader.remaining > 0) {
            val first = reader.u8()
            val length = when {
                first < 192 -> first
                first < 255 -> ((first - 192) shl 8) + reader.u8() + 192
                else -> reader.u32().toInt()
            }
            if (length < 1) throw PgpException("Empty signature subpacket")
            val type = reader.u8() and 0x7f
            action(type, reader.bytes(length - 1))
        }
    }

    /** Checks one RSA signature over [canonicalText] (already CRLF-normalised). */
    internal fun verify(signature: ParsedSignature, canonicalText: ByteArray, key: PgpPublicKey): Boolean {
        val algorithm = when (signature.hashAlgorithm) {
            8 -> "SHA256withRSA"
            9 -> "SHA384withRSA"
            10 -> "SHA512withRSA"
            11 -> "SHA224withRSA"
            else -> throw PgpException("Unsupported or weak hash algorithm ${signature.hashAlgorithm}")
        }
        val trailer = ByteArrayOutputStream().apply {
            write(signature.trailerPrefix)
            write(0x04)
            write(0xff)
            val size = signature.trailerPrefix.size
            write(size ushr 24)
            write(size ushr 16)
            write(size ushr 8)
            write(size)
        }.toByteArray()

        val length = (key.modulus.bitLength() + 7) / 8
        var raw = signature.value.toByteArray()
        if (raw.size > 1 && raw[0].toInt() == 0) raw = raw.copyOfRange(1, raw.size)
        if (raw.size > length) return false
        val padded = ByteArray(length)
        System.arraycopy(raw, 0, padded, length - raw.size, raw.size)

        return try {
            val publicKey = KeyFactory.getInstance("RSA").generatePublic(RSAPublicKeySpec(key.modulus, key.exponent))
            Signature.getInstance(algorithm).run {
                initVerify(publicKey)
                update(canonicalText)
                update(trailer)
                verify(padded)
            }
        } catch (e: java.security.GeneralSecurityException) {
            false
        }
    }

    private fun bigEndian(data: ByteArray): Long {
        var out = 0L
        for (b in data) out = (out shl 8) or (b.toLong() and 0xff)
        return out
    }
}

internal fun ByteArray.toHex(): String = joinToString("") { "%02X".format(it) }

/** Reads and checks the "cleartext signature framework" used by `InRelease` files. */
object ClearSign {
    private const val BEGIN_MESSAGE = "-----BEGIN PGP SIGNED MESSAGE-----"
    private const val BEGIN_SIGNATURE = "-----BEGIN PGP SIGNATURE-----"
    private const val END_SIGNATURE = "-----END PGP SIGNATURE-----"

    private class Parsed(val lines: List<String>, val signatures: List<String>)

    private fun parse(document: String): Parsed {
        val lines = document.replace("\r\n", "\n").split('\n')
        val start = lines.indexOfFirst { it.isNotBlank() }
        if (start < 0 || lines[start].trimEnd() != BEGIN_MESSAGE) {
            throw PgpException("The document is not clear-signed")
        }
        var index = start + 1
        while (index < lines.size && lines[index].isNotBlank()) index++ // "Hash:" headers
        index++
        val message = ArrayList<String>()
        while (index < lines.size && lines[index].trimEnd() != BEGIN_SIGNATURE) {
            val line = lines[index++]
            message.add(if (line.startsWith("- ")) line.substring(2) else line)
        }
        if (index >= lines.size) throw PgpException("The document has no signature")
        val signatures = ArrayList<String>()
        while (index < lines.size) {
            if (lines[index].trimEnd() == BEGIN_SIGNATURE) {
                val block = StringBuilder()
                while (index < lines.size) {
                    val line = lines[index++]
                    block.append(line).append('\n')
                    if (line.trimEnd() == END_SIGNATURE) break
                }
                signatures.add(block.toString())
            } else {
                index++
            }
        }
        return Parsed(message, signatures)
    }

    /**
     * Returns the signed text if at least one signature was made by one of [trusted].
     * Anything else (no signature, an unknown signer, altered text) throws [PgpException].
     */
    fun verify(document: String, trusted: List<PgpPublicKey>): VerifiedDocument {
        val parsed = parse(document)
        val canonical = parsed.lines.joinToString("\r\n") { it.trimEnd(' ', '\t') }.toByteArray(Charsets.UTF_8)
        var failure = "The signature was not made by a trusted key"
        for (armored in parsed.signatures) {
            val signature = try {
                OpenPgp.parseSignatureBlock(armored)
            } catch (e: PgpException) {
                failure = e.message ?: failure
                continue
            }
            if (signature.type != 0x00 && signature.type != 0x01) continue
            if (signature.publicKeyAlgorithm != OpenPgp.ALGORITHM_RSA) {
                failure = "Unsupported signature algorithm ${signature.publicKeyAlgorithm}; only RSA is supported"
                continue
            }
            val candidates = trusted.filter { key ->
                val byFingerprint = signature.issuerFingerprint?.let { it == key.fingerprint }
                val byId = signature.issuerKeyId?.let { it == key.keyId }
                byFingerprint ?: byId ?: true
            }
            if (candidates.isEmpty()) {
                failure = "The index is signed by an unknown key"
                continue
            }
            for (key in candidates) {
                if (OpenPgp.verify(signature, canonical, key)) {
                    return VerifiedDocument(
                        text = parsed.lines.joinToString("\n") + "\n",
                        signerFingerprint = key.fingerprint,
                        signedAtEpochSeconds = signature.createdAt,
                    )
                }
            }
            failure = "The signature does not match the content"
        }
        throw PgpException(failure)
    }
}
