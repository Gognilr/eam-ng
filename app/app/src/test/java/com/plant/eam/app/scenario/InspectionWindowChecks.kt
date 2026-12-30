package com.plant.eam.app.scenario

import com.plant.eam.app.feature.inspection.data.InspectionRows
import com.plant.eam.app.feature.inspection.data.InspectionWindow
import com.plant.eam.app.sync.DownloadedDatasetPage
import com.plant.eam.app.sync.DownloadedDatasetRow
import com.plant.eam.app.sync.MobilePullRequest
import com.plant.eam.app.sync.MobilePullResponse
import com.plant.eam.app.sync.MobileSyncGateway
import com.plant.eam.app.sync.SyncOperationJson
import com.plant.eam.app.sync.SyncOperationResult
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.DisplayName
import org.junit.jupiter.api.Test
import java.util.UUID

abstract class InspectionWindowChecks {
    private val codes = setOf("insp.task", "insp.route", "insp.equip-item", "insp.last-value", "insp.anomaly-open")
    private val id = UUID.randomUUID().toString()
    private val request = MobilePullRequest("1.0.0", emptyMap(), emptyMap())
    private var current = true
    private var writes = 0
    private var held = emptyMap<String, List<DownloadedDatasetRow>>()
    private val rows =
        object : InspectionRows {
            override fun read() = held

            override fun replace(next: Map<String, List<DownloadedDatasetRow>>) {
                writes++
                held = next
            }
        }

    private fun gateway(reply: (MobilePullRequest) -> MobilePullResponse) =
        object : MobileSyncGateway {
            override fun pull(request: MobilePullRequest) = reply(request)

            override fun push(operations: List<SyncOperationJson>): List<SyncOperationResult> = error("下载不能提交")
        }

    private fun page(
        more: Boolean,
        remove: Boolean = false,
        allowed: Boolean = true,
    ) = MobilePullResponse(
        "2026-12-27T08:00:00+08:00",
        "1.0.0",
        mapOf("inspection" to true),
        if (allowed) setOf("inspection:task:execute", "inspection:anomaly:view") else emptySet(),
        null,
        codes.map { code ->
            val json = """{"taskId":"$id","taskVersion":1,"planVersion":0,"hasMaterials":true,"anomalies":[]}"""
            val row = DownloadedDatasetRow(id, 15L, 1L, json)
            DownloadedDatasetPage(
                code,
                if (remove) emptyList() else listOf(row),
                if (remove) listOf(id) else emptyList(),
                null,
                more && code == "insp.route",
            )
        },
    )

    @Test
    @DisplayName("AC-INSP-015 巡检窗口按原人原机整轮收齐，换班和撤权隔离")
    fun removalOnFollowingPageWins() {
        val source =
            gateway {
                assertEquals(0, writes)
                if (it.datasets == null) {
                    page(true)
                } else {
                    assertEquals(codes, it.datasets)
                    codes.forEach { code ->
                        assertEquals(
                            15L,
                            it.windowed
                                .getValue(code)
                                .single()
                                .version,
                        )
                    }
                    page(false, remove = true)
                }
            }
        val result = InspectionWindow(source, rows) { current }.pull(request)
        assertTrue(result.datasets.isEmpty())
        assertEquals(1, writes)
        assertTrue(held.values.all { it.isEmpty() })
    }

    @Test
    fun lateResponseAndRevocation() {
        val window = InspectionWindow(gateway { page(false) }, rows) { current }
        window.pull(request)
        assertTrue(window.delivered)
        assertEquals(5, held.size)
        assertEquals(id, held.getValue("insp.anomaly-open").single().id)
        val revoked = InspectionWindow(gateway { page(false, remove = true, allowed = false) }, rows) { current }
        revoked.pull(request)
        assertFalse(revoked.delivered)
        assertTrue(held.values.all { it.isEmpty() })
        val before = writes
        val switched =
            gateway {
                current = false
                page(false)
            }
        assertThrows(IllegalStateException::class.java) { InspectionWindow(switched, rows) { current }.pull(request) }
        assertEquals(before, writes)
    }

    @Test
    fun invalidPageNeverEntersCommonStore() {
        val source = gateway { page(false).let { p -> p.copy(datasets = p.datasets.dropLast(1)) } }
        val window = InspectionWindow(source, rows) { current }
        assertThrows(IllegalStateException::class.java) { window.pull(request) }
        assertFalse(window.delivered)
        assertTrue(held.values.all { it.isEmpty() })
    }

    @Test
    @DisplayName("AC-INSP-012 专项和核实窗口按新授权分别撤回，切换摘要不混入普通交点")
    fun independentFieldWindows() {
        val base = page(false)
        val special = "insp.special-subtask"
        val hazard = "hazard.my-tasks"

        fun extra(
            code: String,
            key: String,
        ): DownloadedDatasetPage {
            val json = """{"$key":"$id","version":1}"""
            return DownloadedDatasetPage(code, listOf(DownloadedDatasetRow(id, 1, 1, json)), emptyList(), null, false)
        }
        val switch = UUID.randomUUID().toString()
        val contents = """{"taskId":"$switch","taskVersion":1,"planVersion":0,"targetKind":"SWITCH","hasMaterials":false}"""
        val task = DownloadedDatasetRow(switch, 1, 1, contents)
        val next =
            base.copy(
                modules = base.modules + ("hazard" to true),
                permissions = base.permissions + "hazard:hazard:view",
                datasets =
                    base.datasets.map { if (it.code == "insp.task") it.copy(rows = it.rows + task) else it } +
                        extra(special, "subtaskId") + extra(hazard, "hazardId"),
            )
        val stale =
            next.copy(
                datasets =
                    next.datasets.map { page ->
                        if (page.code == hazard) page.copy(rows = listOf(page.rows.single().copy(version = 2))) else page
                    },
            )
        assertThrows(IllegalStateException::class.java) { InspectionWindow(gateway { stale }, rows) { current }.pull(request) }
        assertEquals(0, writes)
        val response = InspectionWindow(gateway { next }, rows) { current }.pull(request)
        assertTrue(response.datasets.isEmpty())
        assertEquals(
            1,
            com.plant.eam.app.feature.inspection.data
                .inspectionPackets(held)
                .size,
        )
        assertEquals(id, held.getValue(special).single().id)
        assertEquals(id, held.getValue(hazard).single().id)
        val onlyHazard = next.copy(permissions = setOf("hazard:hazard:view"))
        InspectionWindow(gateway { onlyHazard }, rows) { current }.pull(request)
        assertEquals(setOf(hazard), held.keys)
        InspectionWindow(gateway { onlyHazard.copy(permissions = emptySet()) }, rows) { current }.pull(request)
        assertTrue(held.isEmpty())
    }
}
