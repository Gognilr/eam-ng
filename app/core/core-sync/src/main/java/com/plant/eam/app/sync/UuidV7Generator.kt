package com.plant.eam.app.sync

import java.security.SecureRandom
import java.time.Instant
import java.util.UUID

private const val UUID_V7_TIMESTAMP_BITS = 48 // hardcode-ok: RFC 9562 规定的 UUIDv7 时间戳字段宽度

object UuidV7Generator {
    fun generate(
        now: Instant,
        random: SecureRandom = SecureRandom(),
    ): UUID {
        val timestamp = now.toEpochMilli()
        require(timestamp >= 0 && timestamp ushr UUID_V7_TIMESTAMP_BITS == 0L) { "UUIDv7 时间戳超出范围" }
        val bytes = ByteArray(16)
        random.nextBytes(bytes)
        for (index in 0 until 6) bytes[index] = (timestamp ushr (40 - index * 8)).toByte()
        bytes[6] = ((bytes[6].toInt() and 0x0f) or 0x70).toByte()
        bytes[8] = ((bytes[8].toInt() and 0x3f) or 0x80).toByte()
        val high = bytes.copyOfRange(0, 8).fold(0L) { result, byte -> (result shl 8) or (byte.toLong() and 0xff) }
        val low = bytes.copyOfRange(8, 16).fold(0L) { result, byte -> (result shl 8) or (byte.toLong() and 0xff) }
        return UUID(high, low)
    }
}
