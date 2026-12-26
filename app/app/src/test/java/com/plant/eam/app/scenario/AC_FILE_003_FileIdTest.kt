@file:Suppress("ktlint:standard:class-naming")

package com.plant.eam.app.scenario

import com.plant.eam.app.sync.UuidV7Generator
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.DisplayName
import org.junit.jupiter.api.Test
import java.security.SecureRandom
import java.time.Instant

@DisplayName("AC-FILE-003 本地文件队列编号使用采集时点生成 UUIDv7")
class AC_FILE_003_FileIdTest {
    @Test
    fun `本地文件队列编号使用采集时点生成 UUIDv7`() {
        val id = UuidV7Generator.generate(Instant.parse("2026-10-01T12:00:00Z"), SecureRandom(byteArrayOf(1, 2, 3)))

        assertEquals(7, id.version())
        assertTrue(id.variant() == 2)
        assertEquals(Instant.parse("2026-10-01T12:00:00Z").toEpochMilli(), id.mostSignificantBits ushr 16)
    }
}
