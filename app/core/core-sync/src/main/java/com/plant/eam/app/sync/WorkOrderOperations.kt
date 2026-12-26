package com.plant.eam.app.sync

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonObject
import java.time.Instant
import java.util.UUID

data class WorkOrderTarget(
    val id: UUID,
    val version: Int,
    val availableActions: Set<String>,
)

sealed interface WorkOrderOperation {
    data class Report(
        val equipment: UUID,
        val location: UUID,
        val installation: UUID,
        val occurredAt: Instant,
        val symptom: String,
    ) : WorkOrderOperation

    data class Take(
        val target: WorkOrderTarget,
    ) : WorkOrderOperation

    data class Log(
        val target: WorkOrderTarget,
        val reason: String,
    ) : WorkOrderOperation

    data class Complete(
        val target: WorkOrderTarget,
        val part: String,
        val mode: String,
        val cause: String,
        val measure: String,
        val techStatus: String,
        val photo: UUID? = null,
    ) : WorkOrderOperation
}

// Q-646 只编码已支持的操作。临时处理需要在线建立跟踪单，不可降为完整修复。
internal const val WORK_ORDER_COMPLETE = "maint.wo.complete"

internal fun requireFullRepair(
    payload: String,
    fileIds: List<String>,
) {
    val body = Json.parseToJsonElement(payload) as? JsonObject
    val record = body?.get("record") as? JsonObject
    require(record?.get("repairResult") == JsonPrimitive("FULL")) { "仅完整修复可补传完工，临时处理请在线办理" }
    require(fileIds.size <= 1) { "完工只能引用一份原照片" }
}

private fun String.checked(limit: Int): String {
    require(isNotBlank() && length <= limit) { "维修记录不能为空或超过字段长度" }
    return this
}

fun OperationQueue.enqueueWork(
    operation: WorkOrderOperation,
    deviceTime: Instant,
    prerequisiteOpId: UUID? = null,
): QueuedOperation {
    val (type, target) =
        when (operation) {
            is WorkOrderOperation.Report -> "maint.wo.report" to null
            is WorkOrderOperation.Take -> "maint.wo.take" to operation.target
            is WorkOrderOperation.Log -> "maint.wo.log" to operation.target
            is WorkOrderOperation.Complete -> WORK_ORDER_COMPLETE to operation.target
        }
    val entity = target?.id ?: (operation as WorkOrderOperation.Report).equipment
    val payload =
        buildJsonObject {
            if (target != null) {
                require(target.version >= 0 && type.substringAfterLast('.') in target.availableActions) { "请刷新工单后按可用动作办理" }
                put("version", target.version)
            }
            prerequisiteOpId?.let { put("prerequisiteOpId", it.toString()) }
            when (operation) {
                is WorkOrderOperation.Report -> {
                    put("equipmentId", operation.equipment.toString())
                    put("locationId", operation.location.toString())
                    put("installationId", operation.installation.toString())
                    put("occurredAt", operation.occurredAt.toString())
                    put("symptom", operation.symptom.checked(500))
                }

                is WorkOrderOperation.Take -> {
                    Unit
                }

                is WorkOrderOperation.Log -> {
                    put("reason", operation.reason.checked(500))
                }

                is WorkOrderOperation.Complete -> {
                    putJsonObject("record") {
                        require(operation.techStatus in setOf("GOOD", "DEFECTIVE", "BAD")) { "技术状态无效" }
                        put("part", operation.part.checked(120))
                        put("mode", operation.mode.checked(120))
                        put("cause", operation.cause.checked(500))
                        put("measure", operation.measure.checked(500))
                        put("repairResult", "FULL")
                        put("techStatus", operation.techStatus)
                    }
                }
            }
        }
    val files = listOfNotNull((operation as? WorkOrderOperation.Complete)?.photo?.toString())
    return enqueue(type, entity.toString(), payload.toString(), files, deviceTime, requiresOnline = false)
}
