package com.plant.eam.app.feature.scan.ui

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.plant.eam.app.feature.scan.data.AssetScanRepository
import com.plant.eam.app.generated.model.AssetScanView.InspectionStatus
import com.plant.eam.app.generated.model.AssetScanView.Installation
import com.plant.eam.app.generated.model.AssetScanView.RepairStatus
import com.plant.eam.app.network.MobileHttpResponseException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import java.io.IOException
import java.time.format.DateTimeFormatter

internal sealed interface ScanState {
    class Reading : ScanState

    data object Loading : ScanState

    class Message(
        val text: String,
    ) : ScanState

    data class Card(
        val byLocation: Boolean,
        val title: String,
        val code: String,
        val locationName: String?,
        val relation: String,
        val owner: String,
        val specialty: String,
        val status: String?,
        val repair: String,
        val inspection: String,
        val asOf: String,
    ) : ScanState
}

// 页面持有，不跨登录或页面重建。相机、扫码头和网络回调统一在主线程消费。
internal class AssetScanViewModel(
    private val scope: CoroutineScope,
    private val repository: AssetScanRepository,
    private val current: () -> Boolean,
    private val onDenied: (MobileHttpResponseException) -> Unit,
) {
    var state by mutableStateOf<ScanState>(ScanState.Reading())
        private set
    private var pending: Job? = null
    private var closed = false

    fun next() {
        if (closed) return
        pending?.cancel()
        state = ScanState.Reading()
    }

    fun close() {
        closed = true
        pending?.cancel()
        state = ScanState.Message("已结束扫码")
    }

    fun unavailable(round: ScanState.Reading) {
        if (state === round) state = ScanState.Message("无法启动扫码，请检查设备和相机权限")
    }

    fun accept(
        round: ScanState.Reading,
        raw: String,
    ) {
        if (state !== round || closed || !current()) return
        state = ScanState.Loading
        pending =
            scope.launch {
                val result =
                    try {
                        repository.query(raw)?.toCard() ?: ScanState.Message("请扫设备码或位置码")
                    } catch (cancelled: CancellationException) {
                        throw cancelled
                    } catch (failure: MobileHttpResponseException) {
                        ensureActive()
                        if (!current()) return@launch
                        if (failure.requiresReauthentication || failure.requiresRemoteWipe) onDenied(failure)
                        ScanState.Message(
                            when (failure.statusCode) {
                                400 -> "标签格式有误，请核对后重扫"
                                401, 403 -> "登录或终端授权已失效，请重新登录"
                                404 -> "未找到对应设备或位置，请核对标签"
                                409 -> "安装记录冲突，请联系设备员核对"
                                426 -> "请升级应用后重试"
                                else -> "查询失败，请稍后重扫"
                            },
                        )
                    } catch (_: IOException) {
                        ScanState.Message(OFFLINE_NOTE)
                    } catch (_: Exception) {
                        ScanState.Message("无法核实设备资料，请重新扫码")
                    }
                ensureActive()
                if (current()) state = result
            }
    }
}

internal const val OFFLINE_NOTE = "本机没有可核实的设备快照，请联网后扫码核对"

private val stamp = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss XXX")

private fun AssetScanRepository.Result.toCard(): ScanState.Card {
    val vacant = view.installation == Installation.VACANT
    val installed = view.installation == Installation.INSTALLED
    val tag = view.tagNo.present("位号未提供")
    val name = view.equipmentName.present("设备名称未提供")
    val relation =
        when (view.installation) {
            Installation.INSTALLED -> {
                if (byLocation) {
                    "当前安装  $name  " + view.equipCode.present("编码未提供")
                } else {
                    "当前位号  $tag"
                }
            }

            Installation.NOT_INSTALLED -> {
                "未安装"
            }

            Installation.REMOVED -> {
                "已拆下，当前未安装"
            }

            Installation.VACANT -> {
                "位置空置，当前未安装设备"
            }
        }
    return ScanState.Card(
        byLocation = byLocation,
        title = if (byLocation) tag else name,
        code = checkNotNull(if (byLocation) view.locationCode else view.equipCode),
        locationName = view.locationName?.takeIf { (byLocation || installed) && it.isNotBlank() },
        relation = relation,
        owner = view.ownerOrgName.present(),
        specialty = if (vacant) "不适用" else view.specialtyCode.present(),
        status = if (vacant) null else usage(view.useStatus),
        repair =
            when {
                vacant -> "不适用"
                view.repairStatus == RepairStatus.RECORDED -> view.lastRepairAt?.format(stamp) ?: "关闭时间未提供"
                view.repairStatus == RepairStatus.NO_RECORD -> "暂无维修记录"
                else -> "未提供"
            },
        inspection =
            when {
                vacant -> "不适用"
                view.inspectionStatus == InspectionStatus.SOURCE_UNAVAILABLE -> "暂无日常巡检数据来源"
                else -> "未提供"
            },
        asOf = view.asOf.format(stamp),
    )
}

private fun String?.present(fallback: String = "未提供") = this?.takeIf { it.isNotBlank() } ?: fallback

// B01 §3.2 使用状态，仅作展示。
private fun usage(value: String?): String =
    when (value) {
        "RUNNING" -> "运行"
        "STANDBY" -> "备用"
        "UNDER_REPAIR" -> "检修中"
        "OUTSOURCED" -> "外修中"
        "IDLE" -> "停用"
        "SEALED" -> "封存"
        "PENDING_SCRAP" -> "待报废"
        "SCRAPPED" -> "已报废"
        else -> "未提供"
    }
