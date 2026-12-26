@file:Suppress("ktlint:standard:class-naming")

package com.plant.eam.app.scenario

import com.plant.eam.app.network.MobileHttpResponseException
import com.plant.eam.app.terminal.OfflineLoginFallbackPolicy
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.DisplayName
import org.junit.jupiter.api.Test
import java.io.IOException

@DisplayName("AC-IAM-002 在线快速登录只在传输中断时进入离线凭据校验")
class AC_IAM_002_OfflineFallbackPolicyTest {
    @Test
    fun `HTTP 拒绝不进入离线登录`() {
        assertFalse(OfflineLoginFallbackPolicy.mayUseOffline(MobileHttpResponseException(401, "快速登录")))
        assertFalse(OfflineLoginFallbackPolicy.mayUseOffline(MobileHttpResponseException(403, "快速登录", "IAM-009")))
    }

    @Test
    fun `只有传输 IO 失败可以尝试离线登录`() {
        assertTrue(OfflineLoginFallbackPolicy.mayUseOffline(IOException("network down")))
        assertFalse(OfflineLoginFallbackPolicy.mayUseOffline(IllegalStateException("信任配置缺失")))
    }
}
