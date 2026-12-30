package com.plant.eam.app.feature.gate

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test

class GateCacheTest {
    @Test
    fun acCtr016OfflineTimeIsNotServerApproval() {
        val time = "2026-12-29T08:00:00+08:00"
        assertEquals("离线缓存时刻 $time", cacheTime(time, false))
        assertEquals("同步时刻 $time", cacheTime(time, true))
        assertEquals("无有效核验缓存", cacheTime(null, false))
    }
}
