@file:Suppress("ktlint:standard:class-naming")

package com.plant.eam.app.scenario

import com.plant.eam.app.network.MobileHttpResponseException
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.DisplayName
import org.junit.jupiter.api.Test

@DisplayName("AC-IAM-005 仅可信服务端 IAM-010 可请求远程清除")
class AC_IAM_005_MobileWipeResponseTest {
    @Test
    fun `only trusted server problem code requests remote wipe and response body is not retained`() {
        val failure =
            MobileHttpResponseException.fromResponse(
                403,
                "同步下载",
                """{"status":403,"code":"IAM-010","detail":"sensitive response"}"""
                    .toResponseBody("application/problem+json".toMediaType()),
            )

        assertTrue(failure.requiresRemoteWipe)
        assertFalse(failure.message.orEmpty().contains("sensitive response"))
    }

    @Test
    fun `wrong status or malformed problem code never requests remote wipe`() {
        val notForbidden =
            MobileHttpResponseException.fromResponse(
                401,
                "登录",
                """{"code":"IAM-010"}""".toResponseBody("application/problem+json".toMediaType()),
            )
        val malformed =
            MobileHttpResponseException.fromResponse(
                403,
                "同步下载",
                """{"code":"IAM-010","detail":"sensitive response"}""".toResponseBody("application/problem+json".toMediaType()),
            )

        assertFalse(notForbidden.requiresRemoteWipe)
        assertFalse(malformed.requiresRemoteWipe)
        assertFalse(malformed.message.orEmpty().contains("sensitive response"))
    }
}
