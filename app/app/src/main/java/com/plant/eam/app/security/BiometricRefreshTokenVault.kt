package com.plant.eam.app.security

import android.os.Build
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import androidx.biometric.BiometricManager
import androidx.biometric.BiometricPrompt
import androidx.core.content.ContextCompat
import androidx.fragment.app.FragmentActivity
import java.security.KeyStore
import java.util.Base64
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

sealed interface RefreshVaultOutcome {
    data object Saved : RefreshVaultOutcome

    data object Cleared : RefreshVaultOutcome

    class Unlocked internal constructor(
        val token: String,
    ) : RefreshVaultOutcome {
        override fun toString(): String = "Unlocked([REDACTED])"
    }

    data class Failed(
        val reason: String,
    ) : RefreshVaultOutcome
}

/** 个人终端刷新令牌使用需逐次用户认证的 Android Keystore AES 密钥加密。 */
class BiometricRefreshTokenVault(
    context: android.content.Context,
) {
    private val preferences = context.applicationContext.getSharedPreferences(PREFERENCES, android.content.Context.MODE_PRIVATE)

    fun hasToken(): Boolean = preferences.contains(ENCRYPTED_TOKEN)

    fun save(
        activity: FragmentActivity,
        token: String,
        callback: (RefreshVaultOutcome) -> Unit,
    ) {
        if (token.isBlank()) return callback(RefreshVaultOutcome.Failed("刷新令牌为空"))
        val cipher =
            try {
                Cipher.getInstance(TRANSFORMATION).apply { init(Cipher.ENCRYPT_MODE, getOrCreateKey()) }
            } catch (_: Exception) {
                return callback(RefreshVaultOutcome.Failed("无法准备设备认证加密"))
            }
        authenticate(activity, cipher, "保存个人终端会话", { callback(RefreshVaultOutcome.Failed(it)) }) { authenticatedCipher ->
            try {
                val encrypted = authenticatedCipher.doFinal(token.toByteArray(Charsets.UTF_8))
                val packed = authenticatedCipher.iv + encrypted
                check(preferences.edit().putString(ENCRYPTED_TOKEN, Base64.getEncoder().encodeToString(packed)).commit()) {
                    "刷新令牌无法安全保存"
                }
                callback(RefreshVaultOutcome.Saved)
            } catch (_: Exception) {
                callback(RefreshVaultOutcome.Failed("刷新令牌无法安全保存"))
            }
        }
    }

    fun unlock(
        activity: FragmentActivity,
        callback: (RefreshVaultOutcome) -> Unit,
    ) {
        val packed =
            try {
                Base64.getDecoder().decode(
                    preferences.getString(ENCRYPTED_TOKEN, null) ?: return callback(RefreshVaultOutcome.Failed("没有已保存的个人会话")),
                )
            } catch (_: Exception) {
                return callback(RefreshVaultOutcome.Failed("已保存的个人会话格式无效"))
            }
        if (packed.size <= IV_BYTES + TAG_BYTES) return callback(RefreshVaultOutcome.Failed("已保存的个人会话格式无效"))
        val iv = packed.copyOfRange(0, IV_BYTES)
        val ciphertext = packed.copyOfRange(IV_BYTES, packed.size)
        val cipher =
            try {
                Cipher.getInstance(TRANSFORMATION).apply {
                    init(Cipher.DECRYPT_MODE, getOrCreateKey(), GCMParameterSpec(TAG_BITS, iv))
                }
            } catch (_: Exception) {
                return callback(RefreshVaultOutcome.Failed("无法准备设备认证解密"))
            }
        authenticate(activity, cipher, "解锁个人终端", { callback(RefreshVaultOutcome.Failed(it)) }) { authenticatedCipher ->
            try {
                val token = authenticatedCipher.doFinal(ciphertext).toString(Charsets.UTF_8)
                if (token.isBlank()) {
                    callback(RefreshVaultOutcome.Failed("已保存的个人会话无效"))
                } else {
                    callback(RefreshVaultOutcome.Unlocked(token))
                }
            } catch (_: Exception) {
                callback(RefreshVaultOutcome.Failed("无法解锁个人终端会话"))
            }
        }
    }

    fun clear() {
        check(preferences.edit().remove(ENCRYPTED_TOKEN).commit()) { "个人终端刷新令牌无法清除" }
        val keyStore = KeyStore.getInstance(ANDROID_KEY_STORE).apply { load(null) }
        if (keyStore.containsAlias(KEY_ALIAS)) keyStore.deleteEntry(KEY_ALIAS)
    }

    private fun authenticate(
        activity: FragmentActivity,
        cipher: Cipher,
        title: String,
        onFailure: (String) -> Unit,
        onSuccess: (Cipher) -> Unit,
    ) {
        val authenticators = allowedAuthenticators()
        val biometricManager = BiometricManager.from(activity)
        if (biometricManager.canAuthenticate(authenticators) != BiometricManager.BIOMETRIC_SUCCESS) {
            return activity.runOnUiThread { onFailure("设备未配置可用的生物识别或屏幕锁定凭据") }
        }
        val prompt =
            BiometricPrompt(
                activity,
                ContextCompat.getMainExecutor(activity),
                object : BiometricPrompt.AuthenticationCallback() {
                    override fun onAuthenticationSucceeded(result: BiometricPrompt.AuthenticationResult) {
                        val authenticatedCipher = result.cryptoObject?.cipher
                        if (authenticatedCipher == null) onFailure("设备认证未返回加密对象") else onSuccess(authenticatedCipher)
                    }

                    override fun onAuthenticationError(
                        errorCode: Int,
                        errString: CharSequence,
                    ) {
                        if (errorCode == BiometricPrompt.ERROR_USER_CANCELED || errorCode == BiometricPrompt.ERROR_NEGATIVE_BUTTON) {
                            onFailure("设备认证已取消")
                        } else {
                            onFailure("设备认证失败")
                        }
                    }
                },
            )
        val info =
            BiometricPrompt.PromptInfo
                .Builder()
                .setTitle(title)
                .setSubtitle("使用此设备已配置的生物识别或屏幕锁定凭据")
                .setAllowedAuthenticators(authenticators)
                .apply {
                    if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R) setNegativeButtonText("取消")
                }.build()
        prompt.authenticate(info, BiometricPrompt.CryptoObject(cipher))
    }

    private fun allowedAuthenticators(): Int =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            BiometricManager.Authenticators.BIOMETRIC_STRONG or BiometricManager.Authenticators.DEVICE_CREDENTIAL
        } else {
            BiometricManager.Authenticators.BIOMETRIC_STRONG
        }

    private fun getOrCreateKey(): SecretKey {
        val keyStore = KeyStore.getInstance(ANDROID_KEY_STORE).apply { load(null) }
        (keyStore.getKey(KEY_ALIAS, null) as? SecretKey)?.let { return it }
        val generator = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, ANDROID_KEY_STORE)
        val builder =
            KeyGenParameterSpec
                .Builder(KEY_ALIAS, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                .setRandomizedEncryptionRequired(true)
                .setUserAuthenticationRequired(true)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            builder.setUserAuthenticationParameters(0, allowedAuthenticators())
        } else {
            @Suppress("DEPRECATION")
            builder.setUserAuthenticationValidityDurationSeconds(-1)
            builder.setInvalidatedByBiometricEnrollment(true)
        }
        generator.init(builder.build())
        return generator.generateKey()
    }

    private companion object {
        const val PREFERENCES = "eam-personal-refresh-vault"
        const val ENCRYPTED_TOKEN = "encrypted-refresh-token"
        const val KEY_ALIAS = "eam-personal-refresh"
        const val ANDROID_KEY_STORE = "AndroidKeyStore"
        const val TRANSFORMATION = "AES/GCM/NoPadding"
        const val IV_BYTES = 12
        const val TAG_BYTES = 16
        const val TAG_BITS = 128
    }
}
