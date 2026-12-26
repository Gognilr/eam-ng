package com.plant.eam.app.security

data class EnrollmentRegistrationCode(
    val scannedAddress: String,
    val code: String,
)

object EnrollmentQrParser {
    private const val PREFIX = "EAM1:ENROLL:"
    private val codeFormat = Regex("[A-Za-z0-9_-]{43}")

    fun parse(
        payload: String,
        trust: EnrollmentTrustPolicy,
    ): EnrollmentRegistrationCode {
        require(payload.startsWith(PREFIX)) { "终端注册码二维码格式无效" }
        val value = payload.removePrefix(PREFIX)
        val separator = value.lastIndexOf(':')
        require(separator > 0 && separator < value.lastIndex) { "终端注册码二维码格式无效" }
        val scannedAddress = value.substring(0, separator)
        val code = value.substring(separator + 1)
        require(codeFormat.matches(code)) { "终端注册码格式无效" }
        trust.validate(scannedAddress)
        return EnrollmentRegistrationCode(scannedAddress, code)
    }
}
