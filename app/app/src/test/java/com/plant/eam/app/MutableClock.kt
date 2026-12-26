package com.plant.eam.app

import java.time.Clock
import java.time.Duration
import java.time.Instant
import java.time.ZoneId

internal class MutableClock(
    private var current: Instant,
    private val zone: ZoneId = ZoneId.of("Asia/Shanghai"),
) : Clock() {
    override fun getZone(): ZoneId = zone

    override fun withZone(zone: ZoneId): Clock = MutableClock(current, zone)

    override fun instant(): Instant = current

    fun advance(duration: Duration) {
        current = current.plus(duration)
    }
}
