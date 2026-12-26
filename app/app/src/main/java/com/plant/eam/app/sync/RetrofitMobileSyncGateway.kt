package com.plant.eam.app.sync

import com.plant.eam.app.generated.api.MobileSyncControllerApi
import com.plant.eam.app.generated.model.DatasetRow
import com.plant.eam.app.generated.model.SyncPullRequest
import com.plant.eam.app.generated.model.SyncPushRequest
import com.plant.eam.app.generated.model.SyncWindowedLocalItem
import com.plant.eam.app.network.MobileHttpResponseException
import com.plant.eam.app.security.OfflineCredential
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import retrofit2.Response
import java.io.IOException
import java.util.UUID

/** App 模块适配生成的 mAPI 客户端；调用方必须从 WorkManager/IO 后台任务调用。 */
class RetrofitMobileSyncGateway(
    private val api: MobileSyncControllerApi,
) : MobileSyncGateway {
    override fun pull(request: MobilePullRequest): MobilePullResponse {
        val response =
            runBlocking(Dispatchers.IO) {
                api
                    .pull(
                        SyncPullRequest(
                            appVersion = request.appVersion,
                            incremental = request.incremental,
                            windowed =
                                request.windowed.mapValues { (_, versions) ->
                                    versions.map { version -> SyncWindowedLocalItem(UUID.fromString(version.id), version.version) }
                                },
                            datasets = request.datasets,
                        ),
                    ).requireBody("下载")
            }
        val minimumAppVersion = requireNotNull(response.minAppVersion) { "同步响应缺少最低 App 版本" }
        MinimumAppVersionPolicy.requireSupported(request.appVersion, minimumAppVersion)
        val serverTime = requireNotNull(response.serverTime) { "同步响应缺少服务器时间" }
        val validUntil = response.credentialsValidUntil?.toInstant()
        val credentials =
            response.credentials?.map { credential ->
                OfflineCredential(
                    userId = requireNotNull(credential.userId) { "离线凭据缺少用户编号" },
                    qrHash = credential.qrHash,
                    cardHash = credential.cardHash,
                    cardSalt = credential.cardSalt,
                    pinHash = requireNotNull(credential.pinHash) { "离线凭据缺少 PIN 校验值" },
                    expiresAt = requireNotNull(validUntil) { "同步响应缺少离线凭据有效截止时点" },
                    name = credential.name,
                    empNo = credential.employeeNo,
                )
            }

        return MobilePullResponse(
            serverTime = serverTime.toString(),
            minAppVersion = minimumAppVersion,
            modules = requireNotNull(response.modules) { "同步响应缺少模块开关" },
            permissions = requireNotNull(response.permissions) { "同步响应缺少权限集合" }.toSet(),
            credentials = credentials,
            datasets = requireNotNull(response.datasets) { "同步响应缺少数据集集合" }.map(::toDownloadedPage),
            credentialsValidUntil = validUntil,
            sharedSessionIdleSeconds = response.sharedSessionIdleSeconds,
        )
    }

    override fun push(operations: List<SyncOperationJson>): List<SyncOperationResult> {
        if (operations.isEmpty()) return emptyList()
        val payload = operations.map(::toApiOperation)
        val results =
            runBlocking(Dispatchers.IO) {
                api.push(SyncPushRequest(ops = payload, receiptVersion = 3)).requireBody("上传").results
            } ?: throw IOException("同步上传响应缺少逐项结果")

        return results.map { result ->
            SyncOperationResult(
                opId = requireNotNull(result.opId) { "同步上传结果缺少操作编号" },
                status = OperationResultStatus.valueOf(requireNotNull(result.status) { "同步上传结果缺少状态" }),
                code = result.code,
                message = result.message,
                originalStatus = result.originalStatus,
            )
        }
    }

    private fun toDownloadedPage(result: com.plant.eam.app.generated.model.DatasetResult): DownloadedDatasetPage =
        DownloadedDatasetPage(
            code = requireNotNull(result.code) { "同步数据集缺少编码" },
            rows = requireNotNull(result.rows) { "同步数据集缺少数据行集合" }.map(::toDownloadedRow),
            deletes = requireNotNull(result.deletes) { "同步数据集缺少删除标记集合" }.map(UUID::toString),
            cursor = result.cursor,
            hasMore = requireNotNull(result.hasMore) { "同步数据集缺少分页状态" },
        )

    private fun toDownloadedRow(row: DatasetRow): DownloadedDatasetRow =
        DownloadedDatasetRow(
            id = requireNotNull(row.id) { "同步数据行缺少对象编号" }.toString(),
            version = requireNotNull(row.version) { "同步数据行缺少版本" },
            syncSeq = row.syncSeq,
            json = JsonObject(requireNotNull(row.fields) { "同步数据行缺少业务字段" }).toString(),
        )

    private fun toApiOperation(operation: SyncOperationJson): JsonElement {
        val body = operation.payload as? JsonObject ?: throw IllegalArgumentException("同步操作载荷必须是 JSON 对象")
        return JsonObject(
            linkedMapOf(
                "opId" to JsonPrimitive(operation.opId),
                "seq" to JsonPrimitive(operation.seq),
                "opType" to JsonPrimitive(operation.opType),
                "entityId" to JsonPrimitive(operation.entityId),
                "payload" to body,
                "fileIds" to JsonArray(operation.fileIds.map(::JsonPrimitive)),
                "deviceTime" to JsonPrimitive(operation.deviceTime),
            ),
        )
    }

    private fun <T> Response<T>.requireBody(action: String): T {
        if (!isSuccessful) {
            throw MobileHttpResponseException.fromResponse(code(), "同步$action", errorBody())
        }
        return body() ?: throw IOException("同步${action}响应为空")
    }
}
