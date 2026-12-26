@file:Suppress("ktlint:standard:class-naming")

package com.plant.eam.app.scenario

import com.plant.eam.app.device.HardwareScanner
import com.plant.eam.app.feature.scan.data.AssetScanRepository
import com.plant.eam.app.feature.scan.ui.AssetScanViewModel
import com.plant.eam.app.feature.scan.ui.ScanState
import com.plant.eam.app.generated.api.AssetScanControllerApi
import com.plant.eam.app.generated.model.AssetScanView
import com.plant.eam.app.generated.model.AssetScanView.InspectionStatus
import com.plant.eam.app.generated.model.AssetScanView.Installation
import com.plant.eam.app.generated.model.AssetScanView.RepairStatus
import com.plant.eam.app.network.MobileHttpResponseException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.DisplayName
import org.junit.jupiter.api.Test
import retrofit2.Response
import java.io.IOException
import java.time.OffsetDateTime

@DisplayName("AC-ASSET-005 手机扫描设备和位置，只看本次实物与位置简卡")
class AC_ASSET_005_AssetScanTest {
    private val eq = "EAM1:EQ:EQ0021001"
    private val loc = "EAM1:LOC:L_21.01"
    private val installed =
        AssetScanView(
            OffsetDateTime.parse("2026-12-26T08:30:00+08:00"),
            Installation.INSTALLED,
            RepairStatus.RECORDED,
            InspectionStatus.SOURCE_UNAVAILABLE,
            "L_21.01",
            "P-2101",
            "循环泵位",
            "EQ0021001",
            "循环泵",
            "STANDBY",
            "属地一",
            "S-A",
            OffsetDateTime.parse("2026-12-25T07:15:00+08:00"),
        )
    private val calls = mutableListOf<String>()
    private var current = true
    private var failure: MobileHttpResponseException? = null
    private var reply: suspend () -> Response<AssetScanView> = { Response.success(installed) }
    private val api =
        object : AssetScanControllerApi {
            override suspend fun assetScanMobile(content: String): Response<AssetScanView> {
                calls.add(content)
                return reply()
            }
        }
    private val model =
        AssetScanViewModel(
            CoroutineScope(Dispatchers.Unconfined),
            AssetScanRepository { api },
            { current },
            { failure = it },
        )

    private fun read(raw: String): ScanState {
        model.next()
        model.accept(model.state as ScanState.Reading, raw)
        return model.state
    }

    @Test
    fun doubleCode() {
        val first = read(eq) as ScanState.Card
        assertEquals("循环泵", first.title)
        assertEquals("EQ0021001", first.code)
        assertTrue(first.relation.contains("P-2101"))
        assertEquals("备用", first.status)
        assertEquals("属地一", first.owner)
        assertEquals("S-A", first.specialty)
        assertTrue(first.asOf.contains("08:30"))
        assertTrue(first.repair.contains("07:15"))
        assertTrue(first.inspection.contains("来源"))
        reply = { Response.success(installed.copy(equipCode = "EQ0021002", repairStatus = RepairStatus.NO_RECORD, lastRepairAt = null)) }
        val second = read(loc) as ScanState.Card
        assertEquals("P-2101", second.title)
        assertEquals("L_21.01", second.code)
        assertTrue(second.relation.contains("EQ0021002"))
        assertFalse(second.toString().contains("EQ0021001"))
        assertEquals("暂无维修记录", second.repair)
        assertEquals(listOf(eq, loc), calls)
    }

    @Test
    fun rejectUnrelated() {
        val invalid =
            listOf(
                "",
                "https://invalid",
                " $eq",
                "$eq ",
                "$loc\n",
                "$loc:more",
                "$loc%",
                "$loc&content=x",
                "$loc/1",
                eq.lowercase(),
                eq.dropLast(1),
                eq + "0",
                "EAM1:EQ:EQ１２３４５６７",
                "EAM1:LOC:",
                "EAM1:LOC:" + "A".repeat(21),
            ) + listOf("USR", "PMT", "PASS", "MP", "ENROLL").map { "EAM1:$it:" + "a".repeat(32) }
        invalid.forEach { assertEquals("请扫设备码或位置码", (read(it) as ScanState.Message).text) }
        assertTrue(calls.isEmpty())
        assertTrue(read("EAM1:LOC:" + "x".repeat(20)) is ScanState.Message)
        assertEquals(1, calls.size)
    }

    @Test
    fun neverCarryOldLocationOrHistory() {
        for ((kind, text) in listOf(Installation.NOT_INSTALLED to "未安装", Installation.REMOVED to "已拆下")) {
            reply = { Response.success(installed.copy(installation = kind, useStatus = "UNKNOWN")) }
            val card = read(eq) as ScanState.Card
            assertTrue(card.relation.contains(text))
            assertFalse(card.toString().contains("P-2101"))
            assertFalse(card.toString().contains("UNKNOWN"))
        }
        reply = { Response.success(installed.copy(installation = Installation.VACANT)) }
        val vacant = read(loc) as ScanState.Card
        assertTrue(vacant.relation.contains("空置"))
        assertFalse(vacant.toString().contains("EQ0021001"))
        assertEquals("不适用", vacant.repair)
        assertEquals("不适用", vacant.inspection)
    }

    @Test
    fun singleFrameAndLateResults() =
        runBlocking {
            val old = CompletableDeferred<Response<AssetScanView>>()
            reply = { old.await() }
            lateinit var emit: (String) -> Unit
            var released = false
            val scanner =
                HardwareScanner { callback ->
                    emit = callback
                    AutoCloseable { released = true }
                }
            val round = model.state as ScanState.Reading
            scanner.start { model.accept(round, it) }.use {
                emit(eq)
                emit(eq)
            }
            assertTrue(released)
            assertEquals(listOf(eq), calls)
            model.next()
            emit(eq)
            assertTrue(model.state is ScanState.Reading)
            reply = { Response.success(installed) }
            val next = read(loc) as ScanState.Card
            old.complete(errorResponse(401))
            assertEquals(next, model.state)
            assertEquals(null, failure)
            val changing = CompletableDeferred<Response<AssetScanView>>()
            reply = { changing.await() }
            read(eq)
            current = false
            changing.complete(Response.success(installed))
            assertFalse(model.state is ScanState.Card)
            read(loc)
            assertEquals(listOf(eq, loc, eq), calls)
            current = true
            val closing = CompletableDeferred<Response<AssetScanView>>()
            reply = { closing.await() }
            read(eq)
            model.close()
            closing.complete(Response.success(installed))
            assertFalse(model.state is ScanState.Card)
        }

    @Test
    fun failures() {
        reply = { throw IOException("PRIVATE") }
        assertTrue((read(eq) as ScanState.Message).text.contains("联网"))
        for (code in listOf(400, 404, 409, 500, 401, 403)) {
            reply = { errorResponse(code) }
            val message = (read(eq) as ScanState.Message).text
            assertFalse(message.contains("PRIVATE") || message.contains("IAM-") || message.contains(code.toString()))
            if (code == 404) assertTrue(message.contains("未找到"))
            if (code == 409) assertTrue(message.contains("冲突"))
            if (code == 401) assertTrue(failure?.requiresReauthentication == true)
            if (code == 403) assertTrue(failure?.requiresRemoteWipe == true)
        }
    }

    private fun errorResponse(code: Int): Response<AssetScanView> =
        Response.error(
            code,
            """{"status":$code,"code":"IAM-010","detail":"PRIVATE"}""".toResponseBody("application/problem+json".toMediaType()),
        )
}
