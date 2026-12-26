package com.plant.eam.app.security

import android.content.Context
import java.security.PublicKey
import java.security.cert.X509Certificate
import java.time.Instant

data class TerminalCsr(
    val pem: String,
    val publicKey: PublicKey,
)

interface TerminalKeyMaterialPort {
    fun createCsr(alias: String): TerminalCsr

    fun install(
        alias: String,
        chain: List<X509Certificate>,
    )

    fun delete(alias: String)
}

data class TerminalRegistration(
    val deviceNo: String,
    val deviceKind: String,
    val mode: TerminalMode,
    val keyAlias: String,
    val notAfter: Instant,
    val renewAt: Instant,
)

interface TerminalRegistrationStore {
    fun save(registration: TerminalRegistration)

    fun load(): TerminalRegistration?

    fun clear()
}

/** 终端登记元数据不属于凭据；此私有应用偏好不保存任何令牌或证书内容。 */
class SharedPreferencesTerminalRegistrationStore(
    context: Context,
) : TerminalRegistrationStore {
    private val preferences = context.applicationContext.getSharedPreferences(PREFERENCES, Context.MODE_PRIVATE)

    override fun save(registration: TerminalRegistration) {
        check(
            preferences
                .edit()
                .putString(DEVICE_NO, registration.deviceNo)
                .putString(DEVICE_KIND, registration.deviceKind)
                .putString(MODE, registration.mode.name)
                .putString(KEY_ALIAS, registration.keyAlias)
                .putString(NOT_AFTER, registration.notAfter.toString())
                .putString(RENEW_AT, registration.renewAt.toString())
                .commit(),
        ) { "终端登记信息无法安全保存" }
    }

    override fun load(): TerminalRegistration? {
        val deviceNo = preferences.getString(DEVICE_NO, null) ?: return null
        return try {
            TerminalRegistration(
                deviceNo = deviceNo,
                deviceKind = requireNotNull(preferences.getString(DEVICE_KIND, null)),
                mode = TerminalMode.valueOf(requireNotNull(preferences.getString(MODE, null))),
                keyAlias = requireNotNull(preferences.getString(KEY_ALIAS, null)),
                notAfter = Instant.parse(requireNotNull(preferences.getString(NOT_AFTER, null))),
                renewAt = Instant.parse(requireNotNull(preferences.getString(RENEW_AT, null))),
            )
        } catch (exception: Exception) {
            throw IllegalStateException("本地终端登记信息无效", exception)
        }
    }

    override fun clear() {
        check(preferences.edit().clear().commit()) { "本地终端登记信息无法清除" }
    }

    private companion object {
        const val PREFERENCES = "eam-terminal-registration"
        const val DEVICE_NO = "device-no"
        const val DEVICE_KIND = "device-kind"
        const val MODE = "mode"
        const val KEY_ALIAS = "key-alias"
        const val NOT_AFTER = "not-after"
        const val RENEW_AT = "renew-at"
    }
}
