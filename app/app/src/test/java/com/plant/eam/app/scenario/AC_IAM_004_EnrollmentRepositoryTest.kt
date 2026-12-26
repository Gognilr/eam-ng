@file:Suppress("ktlint:standard:class-naming")

package com.plant.eam.app.scenario

import com.plant.eam.app.TestCertificates
import com.plant.eam.app.generated.api.MobileDeviceControllerApi
import com.plant.eam.app.generated.model.EnrollmentResponse
import com.plant.eam.app.generated.model.IamDeviceEnrollRequest
import com.plant.eam.app.generated.model.IamDeviceRenewRequest
import com.plant.eam.app.network.MobileHttpResponseException
import com.plant.eam.app.security.EnrollmentTrustConfig
import com.plant.eam.app.security.EnrollmentTrustPolicy
import com.plant.eam.app.security.TerminalCsr
import com.plant.eam.app.security.TerminalKeyMaterialPort
import com.plant.eam.app.security.TerminalRegistration
import com.plant.eam.app.security.TerminalRegistrationStore
import com.plant.eam.app.terminal.TerminalEnrollmentRepository
import kotlinx.coroutines.runBlocking
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.DisplayName
import org.junit.jupiter.api.Test
import retrofit2.Response
import java.security.PublicKey
import java.time.Clock
import java.time.Instant
import java.time.OffsetDateTime
import java.time.ZoneOffset

@DisplayName("AC-IAM-004 终端注册只使用服务端登记身份和已验证证书链")
class AC_IAM_004_EnrollmentRepositoryTest {
    private val now = Instant.parse("2026-10-01T12:00:00Z")

    @Test
    fun `注册二维码地址受部署 origin 限定且请求不含终端类型或模式`() =
        runBlocking {
            val chain = TestCertificates.issuedTerminalChain(now = Instant.parse("2026-10-01T00:00:00Z"))
            val api = RecordingDeviceApi(response(chain))
            val keys = RecordingKeys(chain.leafPublicKey)
            val registrations = RecordingRegistrationStore()
            val repository = repository(api, keys, registrations, chain.rootPem)

            val terminal =
                repository.enroll(
                    enrollmentQr("https://eam.plant.invalid/mobile"),
                    model = "device model",
                    androidVersion = "16",
                    nfcSupported = true,
                )

            assertEquals("A-TERM-01", terminal.deviceNo)
            assertEquals("EX_PAD", terminal.deviceKind)
            assertEquals("SHARED", terminal.mode.name)
            assertEquals("A".repeat(43), api.enrollRequest?.enrollCode)
            assertEquals("CSR", api.enrollRequest?.csrPem)
            assertEquals("device model", api.enrollRequest?.model)
            assertEquals("16", api.enrollRequest?.androidVersion)
            assertTrue(api.enrollRequest?.nfcSupported == true)
            assertFalse(
                api.enrollRequest!!
                    .javaClass.declaredFields
                    .any { it.name in setOf("deviceKind", "mode", "deviceId", "userId") },
            )
            assertTrue(keys.installed)
            assertEquals(terminal, registrations.saved)
        }

    @Test
    fun `非部署地址在生成密钥或发请求前拒绝`() =
        runBlocking {
            val chain = TestCertificates.issuedTerminalChain(now = Instant.parse("2026-10-01T00:00:00Z"))
            val api = RecordingDeviceApi(response(chain))
            val keys = RecordingKeys(chain.leafPublicKey)
            val repository = repository(api, keys, RecordingRegistrationStore(), chain.rootPem)

            assertThrows(IllegalArgumentException::class.java) {
                runBlocking { repository.enroll(enrollmentQr("https://other.plant.invalid/mobile"), null, null, false) }
            }

            assertNull(api.enrollRequest)
            assertFalse(keys.created)
            assertFalse(keys.installed)
        }

    @Test
    fun `证书指纹或服务端设备模式无效时不安装证书不保存登记`() =
        runBlocking {
            val chain = TestCertificates.issuedTerminalChain(now = Instant.parse("2026-10-01T00:00:00Z"))
            val keys = RecordingKeys(chain.leafPublicKey)
            val registrations = RecordingRegistrationStore()
            val invalidFingerprint = RecordingDeviceApi(response(chain).copy(fingerprint = "0".repeat(64)))
            assertThrows(IllegalArgumentException::class.java) {
                runBlocking { repository(invalidFingerprint, keys, registrations, chain.rootPem).enroll(enrollmentQr(), null, null, false) }
            }
            assertFalse(keys.installed)
            assertNull(registrations.saved)

            val invalidMode = RecordingDeviceApi(response(chain).copy(deviceKind = "PHONE", mode = "SHARED"))
            assertThrows(IllegalArgumentException::class.java) {
                runBlocking { repository(invalidMode, keys, registrations, chain.rootPem).enroll(enrollmentQr(), null, null, false) }
            }
            assertFalse(keys.installed)
            assertNull(registrations.saved)
        }

    @Test
    fun `注册码被服务器拒绝时不保留新终端上下文`() =
        runBlocking {
            val chain = TestCertificates.issuedTerminalChain(now = Instant.parse("2026-10-01T00:00:00Z"))
            val api = RecordingDeviceApi(response(chain), enrollmentStatus = 422)
            val keys = RecordingKeys(chain.leafPublicKey)
            val registrations = RecordingRegistrationStore()

            val failure =
                assertThrows(MobileHttpResponseException::class.java) {
                    runBlocking { repository(api, keys, registrations, chain.rootPem).enroll(enrollmentQr(), null, null, false) }
                }

            assertEquals(422, failure.statusCode)
            assertFalse(keys.installed)
            assertNull(registrations.saved)
        }

    @Test
    fun `达到服务端续期时点时使用已登记终端证书提交新 CSR 并安装服务端响应`() =
        runBlocking {
            val newChain = TestCertificates.issuedTerminalChain(now = now)
            val oldRegistration =
                TerminalRegistration(
                    "A-TERM-01",
                    "EX_PAD",
                    com.plant.eam.app.security.TerminalMode.SHARED,
                    "eam-terminal-client",
                    now.plusSeconds(10),
                    now,
                )
            val api = RecordingDeviceApi(response(newChain).copy(renewAt = OffsetDateTime.ofInstant(now, ZoneOffset.UTC)))
            val keys = RecordingKeys(newChain.leafPublicKey)
            val registrations = RecordingRegistrationStore(oldRegistration)

            val renewed = repository(api, keys, registrations, newChain.rootPem).renewIfDue()

            assertEquals("CSR", api.renewRequest?.csrPem)
            assertEquals(oldRegistration.keyAlias, keys.installedAlias)
            assertEquals("A-TERM-01", renewed?.deviceNo)
            assertEquals(renewed, registrations.saved)
            assertTrue(keys.installed)
        }

    @Test
    fun `尚未到服务端续期时点时不发请求也不改变终端登记`() =
        runBlocking {
            val chain = TestCertificates.issuedTerminalChain(now = Instant.parse("2026-10-01T00:00:00Z"))
            val oldRegistration =
                TerminalRegistration(
                    "A-TERM-01",
                    "EX_PAD",
                    com.plant.eam.app.security.TerminalMode.SHARED,
                    "eam-terminal-client",
                    now.plusSeconds(90L * 86_400),
                    now.plusSeconds(30L * 86_400),
                )
            val api = RecordingDeviceApi(response(chain))
            val registrations = RecordingRegistrationStore(oldRegistration)
            val repository = repository(api, RecordingKeys(chain.leafPublicKey), registrations, chain.rootPem)

            assertNull(repository.renewIfDue())
            assertNull(api.renewRequest)
            assertEquals(oldRegistration, registrations.saved)
        }

    private fun repository(
        api: RecordingDeviceApi,
        keys: RecordingKeys,
        registrations: RecordingRegistrationStore,
        rootPem: String,
    ) = TerminalEnrollmentRepository(
        trust = EnrollmentTrustPolicy(EnrollmentTrustConfig("https://eam.plant.invalid", rootPem)),
        api = api,
        keys = keys,
        registrations = registrations,
        clock = Clock.fixed(now, ZoneOffset.UTC),
    )

    private fun enrollmentQr(address: String = "https://eam.plant.invalid/mobile") = "EAM1:ENROLL:$address:${"A".repeat(43)}"

    private fun response(chain: com.plant.eam.app.IssuedTerminalChain) =
        EnrollmentResponse(
            deviceNo = "A-TERM-01",
            deviceKind = "EX_PAD",
            mode = "SHARED",
            certificatePem = chain.leafPem,
            certificateChainPem = chain.chainPem,
            fingerprint = chain.fingerprint,
            notAfter = OffsetDateTime.ofInstant(chain.leaf.notAfter.toInstant(), ZoneOffset.UTC),
            renewAt =
                OffsetDateTime.ofInstant(
                    chain.leaf.notAfter
                        .toInstant()
                        .minusSeconds(30L * 86_400),
                    ZoneOffset.UTC,
                ),
        )

    private class RecordingDeviceApi(
        private val enrollment: EnrollmentResponse,
        private val enrollmentStatus: Int = 200,
    ) : MobileDeviceControllerApi {
        var enrollRequest: IamDeviceEnrollRequest? = null
        var renewRequest: IamDeviceRenewRequest? = null

        override suspend fun confirmWiped(): Response<Unit> = Response.success(Unit)

        override suspend fun enroll(iamDeviceEnrollRequest: IamDeviceEnrollRequest): Response<EnrollmentResponse> {
            enrollRequest = iamDeviceEnrollRequest
            return if (enrollmentStatus in 200..299) {
                Response.success(enrollment)
            } else {
                Response.error(enrollmentStatus, "{}".toResponseBody("application/json".toMediaType()))
            }
        }

        override suspend fun renew(iamDeviceRenewRequest: IamDeviceRenewRequest): Response<EnrollmentResponse> {
            renewRequest = iamDeviceRenewRequest
            return Response.success(enrollment)
        }
    }

    private class RecordingKeys(
        publicKey: PublicKey,
    ) : TerminalKeyMaterialPort {
        private val csr = TerminalCsr("CSR", publicKey)
        var created = false
        var installed = false
        var installedAlias: String? = null

        override fun createCsr(alias: String): TerminalCsr {
            created = true
            return csr
        }

        override fun install(
            alias: String,
            chain: List<java.security.cert.X509Certificate>,
        ) {
            installed = true
            installedAlias = alias
        }

        override fun delete(alias: String) = Unit
    }

    private class RecordingRegistrationStore : TerminalRegistrationStore {
        var saved: TerminalRegistration? = null

        constructor() : this(null)

        constructor(initial: TerminalRegistration?) {
            saved = initial
        }

        override fun save(registration: TerminalRegistration) {
            saved = registration
        }

        override fun load(): TerminalRegistration? = saved

        override fun clear() {
            saved = null
        }
    }
}
