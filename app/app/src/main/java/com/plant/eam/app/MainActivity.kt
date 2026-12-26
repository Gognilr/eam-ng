package com.plant.eam.app

import android.Manifest
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import androidx.activity.compose.setContent
import androidx.activity.result.ActivityResultLauncher
import androidx.activity.result.contract.ActivityResultContracts
import androidx.core.content.ContextCompat
import androidx.fragment.app.FragmentActivity
import androidx.lifecycle.lifecycleScope
import com.plant.eam.app.network.MobileHttpResponseException
import com.plant.eam.app.security.OfflineMedium
import com.plant.eam.app.security.RefreshVaultOutcome
import com.plant.eam.app.terminal.OfflineLoginFallbackPolicy
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.IOException

class MainActivity : FragmentActivity() {
    private lateinit var notificationPermissionLauncher: ActivityResultLauncher<String>
    private var unlockPromptVisible = false

    private val app: EamApplication
        get() = application as EamApplication

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        notificationPermissionLauncher = registerForActivityResult(ActivityResultContracts.RequestPermission()) { }
        setContent {
            EamAppShell(
                app = app,
                onEnroll = ::enroll,
                onQuickLogin = ::quickLogin,
                onPersonalLogin = ::personalLogin,
                onPersonalUnlock = ::requestPersonalUnlockIfRequired,
                onLogout = ::logout,
            )
        }
    }

    override fun onResume() {
        super.onResume()
        requestPersonalUnlockIfRequired()
    }

    override fun dispatchTouchEvent(event: android.view.MotionEvent): Boolean {
        if (event.actionMasked == android.view.MotionEvent.ACTION_DOWN ||
            event.actionMasked == android.view.MotionEvent.ACTION_POINTER_DOWN
        ) {
            app.recordUserActivity()
        }
        return super.dispatchTouchEvent(event)
    }

    private fun enroll(qrPayload: String) {
        lifecycleScope.launch {
            try {
                withContext(Dispatchers.IO) { app.enrollTerminal(qrPayload) }
                app.showStatus("终端注册完成；请使用服务器登记的终端模式登录")
            } catch (exception: Exception) {
                handleFailure(exception, "终端注册失败")
            }
        }
    }

    private fun quickLogin(
        type: String,
        credential: String,
        pin: String,
    ) {
        lifecycleScope.launch {
            try {
                withContext(Dispatchers.IO) { app.authenticationRepository().quickLogin(type, credential, pin) }
                completeLogin()
            } catch (exception: Exception) {
                if (OfflineLoginFallbackPolicy.mayUseOffline(exception)) {
                    try {
                        withContext(Dispatchers.IO) {
                            val medium =
                                when (type) {
                                    "QR" -> OfflineMedium.Qr(credential)
                                    "CARD" -> OfflineMedium.Card(credential)
                                    else -> throw IllegalArgumentException("登录介质无效")
                                }
                            app.completeOfflineLogin(medium, pin)
                        }
                    } catch (offlineFailure: Exception) {
                        handleFailure(offlineFailure, "离线登录未完成")
                    }
                } else {
                    handleFailure(exception, "快速登录失败")
                }
            }
        }
    }

    private fun personalLogin(
        username: String,
        password: String,
    ) {
        lifecycleScope.launch {
            try {
                val result = withContext(Dispatchers.IO) { app.authenticationRepository().personalLogin(username, password) }
                val token = requireNotNull(result.refreshToken) { "个人终端登录响应缺少刷新令牌" }
                app.refreshTokenVault.save(this@MainActivity, token) { outcome ->
                    if (outcome == RefreshVaultOutcome.Saved) {
                        completeLogin()
                    } else {
                        app.abandonPersonalSession()
                    }
                }
            } catch (exception: Exception) {
                handleFailure(exception, "个人终端登录失败")
            }
        }
    }

    private fun logout() {
        lifecycleScope.launch {
            try {
                withContext(Dispatchers.IO) { app.logout() }
            } catch (exception: Exception) {
                handleFailure(exception, "退出登录失败")
            }
        }
    }

    private fun completeLogin() {
        app.completeOnlineLogin()
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
            ContextCompat.checkSelfPermission(this, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
        ) {
            notificationPermissionLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
        }
    }

    private fun requestPersonalUnlockIfRequired() {
        val registration = app.terminalRegistration ?: return
        if (registration.mode != com.plant.eam.app.security.TerminalMode.PERSONAL ||
            app.activeSession() != null || !app.refreshTokenVault.hasToken() || unlockPromptVisible
        ) {
            return
        }
        unlockPromptVisible = true
        window.decorView.post {
            app.refreshTokenVault.unlock(this) { outcome ->
                unlockPromptVisible = false
                if (outcome is RefreshVaultOutcome.Unlocked) refreshPersonalSession(outcome.token)
                if (outcome is RefreshVaultOutcome.Failed) app.showStatus(outcome.reason)
            }
        }
    }

    private fun refreshPersonalSession(refreshToken: String) {
        lifecycleScope.launch {
            try {
                val refreshed =
                    withContext(Dispatchers.IO) {
                        app.authenticationRepository().refreshPersonal(refreshToken)
                    }
                val rotatedToken = requireNotNull(refreshed.refreshToken) { "刷新响应缺少刷新令牌" }
                app.refreshTokenVault.save(this@MainActivity, rotatedToken) { outcome ->
                    if (outcome == RefreshVaultOutcome.Saved) {
                        completeLogin()
                    } else {
                        app.abandonPersonalSession()
                    }
                }
            } catch (exception: Exception) {
                if (exception is MobileHttpResponseException && exception.requiresRemoteWipe) {
                    app.handleInteractiveHttpFailure(exception)
                } else if (exception is MobileHttpResponseException && exception.requiresReauthentication) {
                    app.abandonPersonalSession()
                } else {
                    handleFailure(exception, "个人终端解锁失败")
                }
            }
        }
    }

    private fun handleFailure(
        exception: Exception,
        fallback: String,
    ) {
        if (exception is MobileHttpResponseException && app.handleInteractiveHttpFailure(exception)) return
        val message =
            when (exception) {
                is MobileHttpResponseException -> exception.message ?: fallback
                is IOException -> "厂内网络暂不可用，请连接厂内网络后重试"
                is IllegalArgumentException, is IllegalStateException -> exception.message ?: fallback
                else -> fallback
            }
        app.showStatus(message)
    }
}
