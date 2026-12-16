package io.github.irulune.windroid.core.deps

import io.github.irulune.windroid.core.deps.pgp.OpenPgp
import io.github.irulune.windroid.core.deps.pgp.PgpPublicKey
import java.io.ByteArrayOutputStream
import java.math.BigInteger
import java.security.KeyPair
import java.security.KeyPairGenerator
import java.security.MessageDigest
import java.security.Signature
import java.security.interfaces.RSAPublicKey
import java.util.Base64

/** Builds just enough OpenPGP to create keys and clear-signed documents for tests. */
class TestPgp(private val pair: KeyPair = newKeyPair()) {
    private val keyBody: ByteArray
    private val fingerprint: ByteArray

    init {
        val pub = pair.public as RSAPublicKey
        keyBody = ByteArrayOutputStream().apply {
            write(byteArrayOf(4, 0, 0, 0, 1, 1))
            write(mpi(pub.modulus))
            write(mpi(pub.publicExponent))
        }.toByteArray()
        fingerprint = MessageDigest.getInstance("SHA-1").run {
            update(0x99.toByte())
            update((keyBody.size shr 8).toByte())
            update(keyBody.size.toByte())
            update(keyBody)
            digest()
        }
    }

    val publicKeyBlock: ByteArray get() = packet(6, keyBody)

    val publicKey: PgpPublicKey get() = OpenPgp.parsePublicKeys(publicKeyBlock).single()

    fun clearSign(text: String, hashAlgorithm: Int = 8, signedText: String = text): String {
        val lines = text.removeSuffix("\n").split("\n")
        val canonical = signedText.removeSuffix("\n").split("\n")
            .joinToString("\r\n") { it.trimEnd(' ', '\t') }.toByteArray()

        val keyId = fingerprint.copyOfRange(12, 20)
        val hashed = subpacket(2, byteArrayOf(0x65, 0x00, 0x00, 0x00)) + subpacket(33, byteArrayOf(4) + fingerprint)
        val unhashed = subpacket(16, keyId)
        val prefix = byteArrayOf(4, 1, 1, hashAlgorithm.toByte(), (hashed.size shr 8).toByte(), hashed.size.toByte()) + hashed
        val trailer = prefix + byteArrayOf(4, 0xff.toByte()) + int32(prefix.size)

        val (jca, digestName) = when (hashAlgorithm) {
            2 -> "SHA1withRSA" to "SHA-1"
            10 -> "SHA512withRSA" to "SHA-512"
            else -> "SHA256withRSA" to "SHA-256"
        }
        val signature = Signature.getInstance(jca).run {
            initSign(pair.private)
            update(canonical)
            update(trailer)
            sign()
        }
        val digest = MessageDigest.getInstance(digestName).run {
            update(canonical)
            update(trailer)
            digest()
        }
        val body = prefix + byteArrayOf((unhashed.size shr 8).toByte(), unhashed.size.toByte()) + unhashed +
            digest.copyOf(2) + mpi(BigInteger(1, signature))
        val armor = Base64.getMimeEncoder(64, "\n".toByteArray()).encodeToString(packet(2, body))
        val escaped = lines.joinToString("\n") { if (it.startsWith("-")) "- $it" else it }
        return "-----BEGIN PGP SIGNED MESSAGE-----\nHash: SHA256\n\n$escaped\n" +
            "-----BEGIN PGP SIGNATURE-----\n\n$armor\n-----END PGP SIGNATURE-----\n"
    }

    private fun subpacket(type: Int, data: ByteArray) = byteArrayOf((data.size + 1).toByte(), type.toByte()) + data

    private fun int32(v: Int) = byteArrayOf((v ushr 24).toByte(), (v ushr 16).toByte(), (v ushr 8).toByte(), v.toByte())

    private fun packet(tag: Int, body: ByteArray): ByteArray {
        val header = ByteArrayOutputStream()
        header.write(0xc0 or tag)
        when {
            body.size < 192 -> header.write(body.size)
            body.size < 8384 -> {
                header.write(((body.size - 192) shr 8) + 192)
                header.write((body.size - 192) and 0xff)
            }
            else -> {
                header.write(0xff)
                header.write(int32(body.size))
            }
        }
        return header.toByteArray() + body
    }

    private fun mpi(v: BigInteger): ByteArray {
        val bits = v.bitLength()
        var raw = v.toByteArray()
        if (raw.size > 1 && raw[0].toInt() == 0) raw = raw.copyOfRange(1, raw.size)
        return byteArrayOf((bits shr 8).toByte(), bits.toByte()) + raw
    }

    companion object {
        fun newKeyPair(): KeyPair = KeyPairGenerator.getInstance("RSA").run {
            initialize(2048)
            generateKeyPair()
        }
    }
}

fun resource(path: String): String =
    TestPgp::class.java.getResourceAsStream(path)?.readBytes()?.toString(Charsets.UTF_8)
        ?: throw IllegalStateException("Missing test resource $path")
