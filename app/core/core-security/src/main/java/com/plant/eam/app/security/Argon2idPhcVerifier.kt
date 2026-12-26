package com.plant.eam.app.security

import org.bouncycastle.crypto.generators.Argon2BytesGenerator
import org.bouncycastle.crypto.params.Argon2Parameters
import java.security.MessageDigest
import java.util.Base64

class Argon2idPhcVerifier {
    fun verify(
        rawPassword: CharSequence,
        encoded: String,
    ): Boolean {
        val match = phc.matchEntire(encoded) ?: throw IllegalArgumentException("离线凭据算法或参数不受支持")
        val salt = decodeCanonical(match.groupValues[1], 16)
        val expected = decodeCanonical(match.groupValues[2], 32)
        val parameters =
            Argon2Parameters
                .Builder(Argon2Parameters.ARGON2_id)
                .withVersion(Argon2Parameters.ARGON2_VERSION_13)
                .withMemoryAsKB(MEMORY_KIB)
                .withIterations(ITERATIONS)
                .withParallelism(PARALLELISM)
                .withSalt(salt)
                .build()
        val actual = ByteArray(HASH_LENGTH)
        Argon2BytesGenerator().apply { init(parameters) }.generateBytes(rawPassword.toString().toCharArray(), actual)
        return MessageDigest.isEqual(expected, actual)
    }

    private fun decodeCanonical(
        value: String,
        length: Int,
    ): ByteArray {
        val decoded =
            try {
                Base64.getDecoder().decode(value)
            } catch (exception: IllegalArgumentException) {
                throw IllegalArgumentException("离线凭据 Base64 编码无效", exception)
            }
        require(decoded.size == length && Base64.getEncoder().withoutPadding().encodeToString(decoded) == value) {
            "离线凭据长度或 Base64 编码无效"
        }
        return decoded
    }

    private companion object {
        const val MEMORY_KIB = 16_384
        const val ITERATIONS = 2
        const val PARALLELISM = 1
        const val HASH_LENGTH = 32
        val phc = Regex("^[$]argon2id[$]v=19[$]m=16384,t=2,p=1[$]([A-Za-z0-9+/]{22})[$]([A-Za-z0-9+/]{43})$")
    }
}
