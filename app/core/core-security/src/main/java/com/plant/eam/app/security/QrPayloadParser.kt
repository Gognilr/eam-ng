package com.plant.eam.app.security

import java.security.MessageDigest

data class UserQrCredential(
    val value: String,
)

object QrPayloadParser {
    private val userPayload = Regex("EAM1:USR:[0-9a-f]{32}")

    fun parseUser(payload: String): UserQrCredential {
        require(userPayload.matches(payload)) { "个人二维码格式无效" }
        return UserQrCredential(payload)
    }

    fun sha256(value: String): String = MessageDigest.getInstance("SHA-256").digest(value.toByteArray(Charsets.UTF_8)).toLowerHex()

    private fun ByteArray.toLowerHex(): String = joinToString("") { "%02x".format(it) }
}
