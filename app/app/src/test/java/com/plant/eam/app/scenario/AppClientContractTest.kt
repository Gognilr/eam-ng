package com.plant.eam.app.scenario

import com.plant.eam.app.device.NfcForegroundGate
import com.plant.eam.app.device.PhotoWatermarkPlanner
import com.plant.eam.app.device.QrPayloadRouter
import com.plant.eam.app.device.ScannerLifecycleState
import com.plant.eam.app.device.WatermarkLocation
import com.plant.eam.app.release.ReleaseManifest
import com.plant.eam.app.release.ReleaseManifestPolicy
import com.plant.eam.app.security.TerminalMode
import com.plant.eam.app.signature.InkPolicy
import com.plant.eam.app.signature.InkStroke
import com.plant.eam.app.signature.SignatureInputPolicy
import com.plant.eam.app.sync.NotificationBodyPolicy
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.DisplayName
import org.junit.jupiter.api.Test
import java.time.Instant

@DisplayName("WP-1.17 客户端契约：扫码、NFC、隐私、水印、签名和升级均失败关闭")
class AppClientContractTest {
    @Test
    fun `未知二维码拒绝且 NFC 仅前台读取`() {
        assertThrows(IllegalArgumentException::class.java) { QrPayloadRouter.route("https://outside.invalid") }
        assertFalse(NfcForegroundGate.canRead(ScannerLifecycleState.BACKGROUND))
        assertTrue(NfcForegroundGate.canRead(ScannerLifecycleState.FOREGROUND))
    }

    @Test
    fun `共用终端通知不显示个人正文且水印不使用 GPS`() {
        assertEquals("有新任务", NotificationBodyPolicy.display("个人消息正文", TerminalMode.SHARED))
        assertEquals("个人消息正文", NotificationBodyPolicy.display("个人消息正文", TerminalMode.PERSONAL))
        val watermark = PhotoWatermarkPlanner.plan(Instant.EPOCH, WatermarkLocation.Qr("EAM1:LOC:DEMO-LOC"), "测试人员", "DEMO-1")
        assertEquals(1920, watermark.maximumLongEdgePixels)
        assertEquals(85, watermark.jpegQuality)
        assertFalse(watermark.usesGps)
    }

    @Test
    fun `签名忽略第二触点并要求参数配置的质量阈值`() {
        val policy = SignatureInputPolicy(InkPolicy(minStrokes = 2, minWidthFraction = 0.25f, minPoints = 20))
        val accepted =
            listOf(
                InkStroke(pointerId = 1, normalizedWidth = 0.3f, pointCount = 10),
                InkStroke(pointerId = 1, normalizedWidth = 0.3f, pointCount = 10),
            )
        assertTrue(policy.isValid(accepted))
        assertFalse(policy.isValid(accepted.dropLast(1)))
        assertFalse(policy.isValid(listOf(InkStroke(1, 0.2f, 20), InkStroke(1, 0.2f, 20))))
        assertEquals(listOf(1), policy.acceptedPointerIds(listOf(1, 2, 3)))
    }

    @Test
    fun `无发行清单或哈希来源不可信时不允许升级`() {
        val policy = ReleaseManifestPolicy("https://eam.plant.invalid")
        assertFalse(policy.evaluate(null, null).available)
        val manifest = ReleaseManifest("2.0.0", "https://attacker.invalid/app.apk", "0".repeat(64))
        assertThrows(IllegalArgumentException::class.java) { policy.evaluate(manifest, "0".repeat(64)) }
        assertThrows(IllegalArgumentException::class.java) {
            policy.evaluate(manifest.copy(downloadUrl = "https://eam.plant.invalid/app.apk"), "1".repeat(64))
        }
    }
}
