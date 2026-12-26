@file:Suppress("ktlint:standard:class-naming")

package com.plant.eam.app.scenario

import com.plant.eam.app.security.RemoteWipeCoordinator
import com.plant.eam.app.security.RemoteWipePort
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.DisplayName
import org.junit.jupiter.api.Test

@DisplayName("AC-IAM-005 远程清除完成所有本地清理后才确认")
class AC_IAM_005_RemoteWipeTest {
    @Test
    fun `先清除数据和令牌并通过终端证书确认再删除证书`() {
        val events = mutableListOf<String>()
        val coordinator =
            RemoteWipeCoordinator(
                object : RemoteWipePort {
                    override fun clearEncryptedDatabase() {
                        events += "database"
                    }

                    override fun clearFileQueue() {
                        events += "files"
                    }

                    override fun clearDeviceCertificate() {
                        events += "certificate"
                    }

                    override fun clearTokens() {
                        events += "tokens"
                    }

                    override fun confirmWiped() {
                        events += "confirm"
                    }
                },
            )

        coordinator.execute()

        assertEquals(listOf("database", "files", "tokens", "confirm", "certificate"), events)
    }

    @Test
    fun `文件清理失败仍尝试清理令牌但不发送确认`() {
        val events = mutableListOf<String>()
        val coordinator =
            RemoteWipeCoordinator(
                object : RemoteWipePort {
                    override fun clearEncryptedDatabase() {
                        events += "database"
                    }

                    override fun clearFileQueue() {
                        events += "files"
                        error("文件队列清理失败")
                    }

                    override fun clearDeviceCertificate() {
                        events += "certificate"
                    }

                    override fun clearTokens() {
                        events += "tokens"
                    }

                    override fun confirmWiped() {
                        events += "confirm"
                    }
                },
            )

        assertThrows(IllegalStateException::class.java) { coordinator.execute() }
        assertEquals(listOf("database", "files", "tokens"), events)
    }

    @Test
    fun `数据库清理失败仍尝试清理文件和令牌但不发送确认`() {
        val events = mutableListOf<String>()
        val coordinator =
            RemoteWipeCoordinator(
                object : RemoteWipePort {
                    override fun clearEncryptedDatabase() {
                        events += "database"
                        error("数据库清理失败")
                    }

                    override fun clearFileQueue() {
                        events += "files"
                    }

                    override fun clearDeviceCertificate() {
                        events += "certificate"
                    }

                    override fun clearTokens() {
                        events += "tokens"
                    }

                    override fun confirmWiped() {
                        events += "confirm"
                    }
                },
            )

        assertThrows(IllegalStateException::class.java) { coordinator.execute() }
        assertEquals(listOf("database", "files", "tokens"), events)
    }

    @Test
    fun `令牌清理失败不发送确认且不删除终端证书`() {
        val events = mutableListOf<String>()
        val coordinator =
            RemoteWipeCoordinator(
                object : RemoteWipePort {
                    override fun clearEncryptedDatabase() {
                        events += "database"
                    }

                    override fun clearFileQueue() {
                        events += "files"
                    }

                    override fun clearDeviceCertificate() {
                        events += "certificate"
                    }

                    override fun clearTokens() {
                        events += "tokens"
                        error("令牌清理失败")
                    }

                    override fun confirmWiped() {
                        events += "confirm"
                    }
                },
            )

        assertThrows(IllegalStateException::class.java) { coordinator.execute() }
        assertEquals(listOf("database", "files", "tokens"), events)
    }

    @Test
    fun `远程确认失败时保留终端证书以供重试`() {
        val events = mutableListOf<String>()
        val coordinator =
            RemoteWipeCoordinator(
                object : RemoteWipePort {
                    override fun clearEncryptedDatabase() {
                        events += "database"
                    }

                    override fun clearFileQueue() {
                        events += "files"
                    }

                    override fun clearDeviceCertificate() {
                        events += "certificate"
                    }

                    override fun clearTokens() {
                        events += "tokens"
                    }

                    override fun confirmWiped() {
                        events += "confirm"
                        error("服务端确认失败")
                    }
                },
            )

        assertThrows(IllegalStateException::class.java) { coordinator.execute() }
        assertEquals(listOf("database", "files", "tokens", "confirm"), events)
    }
}
