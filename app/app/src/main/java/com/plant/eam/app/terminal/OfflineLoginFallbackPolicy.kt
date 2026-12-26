package com.plant.eam.app.terminal

import java.io.IOException

object OfflineLoginFallbackPolicy {
    /** HTTP 拒绝、信任配置和协议错误不能降级成离线登录。 */
    fun mayUseOffline(failure: Throwable): Boolean = failure is IOException
}
