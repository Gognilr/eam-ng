package com.plant.eam.app.terminal

import com.plant.eam.app.generated.api.MobileDeviceControllerApi
import com.plant.eam.app.generated.model.EnrollmentResponse
import com.plant.eam.app.generated.model.IamDeviceEnrollRequest
import com.plant.eam.app.generated.model.IamDeviceRenewRequest
import com.plant.eam.app.network.MobileHttpResponseException
import com.plant.eam.app.security.EnrollmentQrParser
import com.plant.eam.app.security.EnrollmentTrustPolicy
import com.plant.eam.app.security.IssuedTerminalCertificateChainValidator
import com.plant.eam.app.security.TerminalCsr
import com.plant.eam.app.security.TerminalKeyMaterialPort
import com.plant.eam.app.security.TerminalMode
import com.plant.eam.app.security.TerminalRegistration
import com.plant.eam.app.security.TerminalRegistrationStore
import retrofit2.Response
import java.io.IOException
import java.security.PublicKey
import java.security.cert.X509Certificate
import java.time.Clock
import java.time.Instant

/** App 模块边界适配 OpenAPI 生成的 mAPI DTO，不让 core-security 依赖客户端生成物。 */
class TerminalEnrollmentRepository(
    private val trust: EnrollmentTrustPolicy,
    private val api: MobileDeviceControllerApi,
    private val keys: TerminalKeyMaterialPort,
    private val registrations: TerminalRegistrationStore,
    private val clock: Clock = Clock.systemUTC(),
    private val certificateValidator: IssuedTerminalCertificateChainValidator = IssuedTerminalCertificateChainValidator(clock),
    private val keyAlias: String = DEFAULT_KEY_ALIAS,
) {
    suspend fun enroll(
        qrPayload: String,
        model: String?,
        androidVersion: String?,
        nfcSupported: Boolean,
    ): TerminalRegistration {
        check(registrations.load() == null) { "终端已注册，不能重复登记" }
        val registrationCode = EnrollmentQrParser.parse(qrPayload, trust)
        val csr: TerminalCsr = keys.createCsr(keyAlias)
        val response =
            api
                .enroll(
                    IamDeviceEnrollRequest(
                        enrollCode = registrationCode.code,
                        csrPem = csr.pem,
                        model = model,
                        androidVersion = androidVersion,
                        nfcSupported = nfcSupported,
                    ),
                ).requireEnrollment()
        val validated = validateResponse(response, csr.publicKey, keyAlias)
        try {
            keys.install(keyAlias, validated.certificateChain)
            registrations.save(validated.registration)
        } catch (exception: Exception) {
            runCatching { keys.delete(keyAlias) }
            throw IllegalStateException("终端证书或登记信息无法安全保存", exception)
        }
        return validated.registration
    }

    /** 到达服务器下发的 renewAt 后，以现有不可导出私钥重新签 CSR。 */
    suspend fun renewIfDue(): TerminalRegistration? {
        val current = requireNotNull(registrations.load()) { "终端尚未注册，不能续期" }
        val now = clock.instant()
        check(current.notAfter.isAfter(now)) { "终端证书已过期，不能通过续期恢复身份" }
        if (now.isBefore(current.renewAt)) return null

        val csr = keys.createCsr(current.keyAlias)
        val response = api.renew(IamDeviceRenewRequest(csr.pem)).requireEnrollment()
        val validated = validateResponse(response, csr.publicKey, current.keyAlias)
        check(validated.registration.deviceNo == current.deviceNo) { "续期响应终端编号与本地登记不一致" }
        try {
            keys.install(current.keyAlias, validated.certificateChain)
            registrations.save(validated.registration)
        } catch (exception: Exception) {
            throw IllegalStateException("续期证书或登记信息无法安全保存", exception)
        }
        return validated.registration
    }

    private fun validateResponse(
        response: EnrollmentResponse,
        publicKey: PublicKey,
        alias: String,
    ): ValidatedEnrollment {
        val deviceNo = requireNotNull(response.deviceNo?.takeIf(String::isNotBlank)) { "注册响应缺少终端编号" }
        val deviceKind = requireNotNull(response.deviceKind) { "注册响应缺少服务端终端类型" }
        val mode =
            requireNotNull(response.mode) { "注册响应缺少服务端终端模式" }.let {
                runCatching { TerminalMode.valueOf(it) }.getOrElse { throw IllegalArgumentException("注册响应终端模式无效") }
            }
        require(mode in allowedModes(deviceKind)) { "注册响应终端类型与模式不匹配" }
        val certificatePem = requireNotNull(response.certificatePem) { "注册响应缺少终端证书" }
        val chainPem = requireNotNull(response.certificateChainPem) { "注册响应缺少终端证书链" }
        val fingerprint = requireNotNull(response.fingerprint) { "注册响应缺少终端证书指纹" }
        val certificates = certificateValidator.validate(certificatePem, chainPem, fingerprint, publicKey, trust.privateRoot)
        val leaf = certificates.first()
        val notAfter = requireNotNull(response.notAfter) { "注册响应缺少终端证书到期时点" }.toInstant()
        require(notAfter == leaf.notAfter.toInstant()) { "注册响应到期时点与终端证书不一致" }
        require(notAfter.isAfter(clock.instant())) { "终端证书已过期" }
        val renewAt = requireNotNull(response.renewAt) { "注册响应缺少证书续期时点" }.toInstant()
        require(!renewAt.isAfter(notAfter)) { "证书续期时点晚于证书到期时点" }
        return ValidatedEnrollment(
            TerminalRegistration(deviceNo, deviceKind, mode, alias, notAfter, renewAt),
            certificates,
        )
    }

    private fun allowedModes(deviceKind: String): Set<TerminalMode> =
        when (deviceKind) {
            "EX_PAD" -> setOf(TerminalMode.SHARED)
            "EX_PHONE" -> setOf(TerminalMode.SHARED, TerminalMode.PERSONAL)
            "PHONE" -> setOf(TerminalMode.PERSONAL)
            else -> throw IllegalArgumentException("注册响应终端类型无效")
        }

    private data class ValidatedEnrollment(
        val registration: TerminalRegistration,
        val certificateChain: List<X509Certificate>,
    )

    private fun Response<EnrollmentResponse>.requireEnrollment(): EnrollmentResponse {
        if (!isSuccessful) {
            throw MobileHttpResponseException.fromResponse(code(), "终端注册", errorBody())
        }
        return body() ?: throw IOException("终端注册响应为空")
    }

    private companion object {
        const val DEFAULT_KEY_ALIAS = "eam-terminal-client"
    }
}
