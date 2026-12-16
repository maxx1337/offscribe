package de.offscribe.core.crypto

import java.math.BigInteger
import java.security.AlgorithmParameters
import java.security.KeyFactory
import java.security.KeyPairGenerator
import java.security.PrivateKey
import java.security.SecureRandom
import java.security.Signature
import java.security.interfaces.ECPublicKey
import java.security.spec.ECGenParameterSpec
import java.security.spec.ECParameterSpec
import java.security.spec.ECPoint
import java.security.spec.ECPrivateKeySpec
import java.security.spec.ECPublicKeySpec
import javax.crypto.KeyAgreement

/** [EccP256] via the Java Cryptography Architecture (JVM and Android). */
class JcaEccP256(
    private val accountKey: PrivateKey,
    override val accountPublicKey: ByteArray = ByteArray(0),
) : EccP256 {
    private val random = SecureRandom()

    override fun agreeWithAccountKey(peerPublicKey: ByteArray): ByteArray = try {
        val agreement = KeyAgreement.getInstance("ECDH")
        agreement.init(accountKey)
        agreement.doPhase(decodePoint(peerPublicKey), true)
        agreement.generateSecret()
    } catch (e: Exception) {
        ByteArray(0)
    }

    override fun createEphemeral(): EccEphemeralKey {
        val generator = KeyPairGenerator.getInstance("EC")
        generator.initialize(ECGenParameterSpec("secp256r1"), random)
        val pair = generator.generateKeyPair()
        val public = encodePoint((pair.public as ECPublicKey).w)
        return object : EccEphemeralKey {
            override val publicKey: ByteArray = public
            override fun agree(peerPublicKey: ByteArray): ByteArray = try {
                val agreement = KeyAgreement.getInstance("ECDH")
                agreement.init(pair.private)
                agreement.doPhase(decodePoint(peerPublicKey), true)
                agreement.generateSecret()
            } catch (e: Exception) {
                ByteArray(0)
            }
        }
    }

    override fun signWithAccountKey(message: ByteArray): ByteArray = try {
        val signer = Signature.getInstance("SHA256withECDSA")
        signer.initSign(accountKey, random)
        signer.update(message)
        derToRaw(signer.sign())
    } catch (e: Exception) {
        ByteArray(0)
    }

    override fun randomBytes(count: Int): ByteArray = ByteArray(count).also { random.nextBytes(it) }

    companion object {
        private val params: ECParameterSpec by lazy {
            AlgorithmParameters.getInstance("EC").apply { init(ECGenParameterSpec("secp256r1")) }
                .getParameterSpec(ECParameterSpec::class.java)
        }

        /** From the account key PEM: `EC PRIVATE KEY` (SEC 1, as `user-safe-key` delivers it) or `PRIVATE KEY` (PKCS#8). */
        fun fromPem(pem: String): JcaEccP256 {
            val block = Pem.decode(pem)
            val der = block.der
            try {
                val scalar = if (block.label == "EC PRIVATE KEY") sec1PrivateScalar(der) else null
                val key = if (scalar != null) {
                    KeyFactory.getInstance("EC").generatePrivate(ECPrivateKeySpec(BigInteger(1, scalar), params))
                } else {
                    KeyFactory.getInstance("EC").generatePrivate(java.security.spec.PKCS8EncodedKeySpec(der))
                }
                return JcaEccP256(key, if (scalar != null) sec1PublicPoint(der) else ByteArray(0))
            } finally {
                der.fill(0)
            }
        }

        /** SEC 1 `ECPrivateKey ::= SEQUENCE { version 1, privateKey OCTET STRING, ... }`: returns the 32-byte scalar. */
        internal fun sec1PrivateScalar(der: ByteArray): ByteArray {
            var at = 0
            fun length(): Int {
                val first = der[at++].toInt() and 0xff
                if (first < 0x80) return first
                var n = 0
                repeat(first and 0x7f) { n = (n shl 8) or (der[at++].toInt() and 0xff) }
                return n
            }
            require(der[at++] == 0x30.toByte()) { "Not a SEC 1 key" }
            length()
            require(der[at++] == 0x02.toByte()) { "Not a SEC 1 key" }
            val versionLength = length()
            at += versionLength
            require(der[at++] == 0x04.toByte()) { "Not a SEC 1 key" }
            val n = length()
            return der.copyOfRange(at, at + n)
        }

        /** The optional `[1] publicKey BIT STRING` of a SEC 1 key (`03 42 00 04 …`): the 65-byte point, or empty. */
        internal fun sec1PublicPoint(der: ByteArray): ByteArray {
            for (i in 0..der.size - 68) {
                if (der[i] == 0x03.toByte() && der[i + 1] == 0x42.toByte() && der[i + 2] == 0.toByte() && der[i + 3] == 4.toByte()) {
                    return der.copyOfRange(i + 3, i + 68)
                }
            }
            return ByteArray(0)
        }

        fun encodePoint(point: ECPoint): ByteArray =
            byteArrayOf(4) + fixed(point.affineX.toByteArray()) + fixed(point.affineY.toByteArray())

        fun decodePoint(bytes: ByteArray): ECPublicKey {
            require(bytes.size == 65 && bytes[0] == 4.toByte()) { "Expected an uncompressed P-256 point" }
            val point = ECPoint(BigInteger(1, bytes.copyOfRange(1, 33)), BigInteger(1, bytes.copyOfRange(33, 65)))
            return KeyFactory.getInstance("EC").generatePublic(ECPublicKeySpec(point, params)) as ECPublicKey
        }

        private fun fixed(bytes: ByteArray): ByteArray = when {
            bytes.size == 32 -> bytes
            bytes.size > 32 -> bytes.copyOfRange(bytes.size - 32, bytes.size)
            else -> ByteArray(32 - bytes.size) + bytes
        }

        /** DER `SEQUENCE { INTEGER r, INTEGER s }` to raw `r || s`. */
        fun derToRaw(der: ByteArray): ByteArray {
            var at = 2
            if (der[1].toInt() and 0x80 != 0) at += der[1].toInt() and 0x7f
            fun integer(): ByteArray {
                require(der[at++] == 0x02.toByte())
                val n = der[at++].toInt() and 0xff
                return der.copyOfRange(at, at + n).also { at += n }
            }
            return fixed(integer()) + fixed(integer())
        }

        /** Raw `r || s` to DER, for verifying with JCA. */
        fun rawToDer(raw: ByteArray): ByteArray {
            fun integer(bytes: ByteArray): ByteArray {
                val value = BigInteger(1, bytes).toByteArray()
                return byteArrayOf(0x02, value.size.toByte()) + value
            }
            val body = integer(raw.copyOfRange(0, 32)) + integer(raw.copyOfRange(32, 64))
            return byteArrayOf(0x30, body.size.toByte()) + body
        }
    }
}
