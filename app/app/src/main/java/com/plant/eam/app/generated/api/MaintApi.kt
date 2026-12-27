package com.plant.eam.app.generated.api

import com.plant.eam.app.generated.infrastructure.CollectionFormats.*
import retrofit2.http.*
import retrofit2.Response
import okhttp3.RequestBody
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

import com.plant.eam.app.generated.model.CaseHint
import com.plant.eam.app.generated.model.DeskReceipt
import com.plant.eam.app.generated.model.DraftWrite
import com.plant.eam.app.generated.model.ExecutionInput
import com.plant.eam.app.generated.model.ExecutionView
import com.plant.eam.app.generated.model.FieldAction
import com.plant.eam.app.generated.model.FieldOrder
import com.plant.eam.app.generated.model.PageResultDeskRow
import com.plant.eam.app.generated.model.RepairTarget
import com.plant.eam.app.generated.model.ReportImage

interface MaintApi {
    /**
     * POST mapi/v1/maint/desk/{id}/actions/{action}
     * 受控终端在线提交、接单和拒单
     *
     * Responses:
     *  - 200: OK
     *
     * @param idempotencyKey
     * @param id
     * @param action
     * @param fieldAction
     * @return [DeskReceipt]
     */
    @POST("mapi/v1/maint/desk/{id}/actions/{action}")
    suspend fun maintFieldAct(@Header("Idempotency-Key") idempotencyKey: java.util.UUID, @Path("id") id: java.util.UUID, @Path("action") action: kotlin.String, @Body fieldAction: FieldAction): Response<DeskReceipt>

    /**
     * POST mapi/v1/maint/desk
     * 保存报修草稿，同号同内容可回读原回执
     *
     * Responses:
     *  - 200: OK
     *
     * @param idempotencyKey
     * @param draftWrite
     * @return [DeskReceipt]
     */
    @POST("mapi/v1/maint/desk")
    suspend fun maintFieldDraft(@Header("Idempotency-Key") idempotencyKey: java.util.UUID, @Body draftWrite: DraftWrite): Response<DeskReceipt>

    /**
     * GET mapi/v1/maint/execution/{id}
     * 按工单查询执行、用料、验收与履历
     *
     * Responses:
     *  - 200: OK
     *
     * @param id
     * @return [ExecutionView]
     */
    @GET("mapi/v1/maint/execution/{id}")
    suspend fun maintFieldExecutionView(@Path("id") id: java.util.UUID): Response<ExecutionView>

    /**
     * POST mapi/v1/maint/execution/{id}/actions/{action}
     * 办理本轮维修动作并返回原号回执
     *
     * Responses:
     *  - 200: OK
     *
     * @param id
     * @param action
     * @param idempotencyKey
     * @param executionInput
     * @return [DeskReceipt]
     */
    @POST("mapi/v1/maint/execution/{id}/actions/{action}")
    suspend fun maintFieldExecutionWrite(@Path("id") id: java.util.UUID, @Path("action") action: kotlin.String, @Header("Idempotency-Key") idempotencyKey: java.util.UUID, @Body executionInput: ExecutionInput): Response<DeskReceipt>

    /**
     * GET mapi/v1/maint/desk/{id}
     * 按当前授权回读原件、版本和可办动作
     *
     * Responses:
     *  - 200: OK
     *
     * @param id
     * @return [FieldOrder]
     */
    @GET("mapi/v1/maint/desk/{id}")
    suspend fun maintFieldGet(@Path("id") id: java.util.UUID): Response<FieldOrder>

    /**
     * GET mapi/v1/maint/desk
     * 按当前范围查本人或可见工单
     *
     * Responses:
     *  - 200: OK
     *
     * @param mine  (optional, default to true)
     * @param status  (optional)
     * @param keyword  (optional)
     * @param page  (optional, default to 1)
     * @param size  (optional, default to 20)
     * @return [PageResultDeskRow]
     */
    @GET("mapi/v1/maint/desk")
    suspend fun maintFieldList(@Query("mine") mine: kotlin.Boolean? = true, @Query("status") status: kotlin.String? = null, @Query("keyword") keyword: kotlin.String? = null, @Query("page") page: kotlin.Int? = 1, @Query("size") size: kotlin.Int? = 20): Response<PageResultDeskRow>

    /**
     * GET mapi/v1/maint/desk/{id}/photos/{fileId}
     * 核对本单报修照片并返回缩略图
     *
     * Responses:
     *  - 200: OK
     *
     * @param id
     * @param fileId
     * @return [ReportImage]
     */
    @GET("mapi/v1/maint/desk/{id}/photos/{fileId}")
    suspend fun maintFieldPhoto(@Path("id") id: java.util.UUID, @Path("fileId") fileId: java.util.UUID): Response<ReportImage>

    /**
     * GET mapi/v1/maint/desk/similar
     * 按设备与选定现象查获权已发布案例
     *
     * Responses:
     *  - 200: OK
     *
     * @param equipmentId
     * @param phenomena
     * @return [kotlin.collections.List<CaseHint>]
     */
    @GET("mapi/v1/maint/desk/similar")
    suspend fun maintFieldSimilar(@Query("equipmentId") equipmentId: java.util.UUID, @Query("phenomena") phenomena: kotlin.String): Response<kotlin.collections.List<CaseHint>>

    /**
     * GET mapi/v1/maint/desk/target
     * 按实物编码或位号核对安装和可用字典
     *
     * Responses:
     *  - 200: OK
     *
     * @param code
     * @param location  (optional, default to false)
     * @param occurredAt  (optional)
     * @return [RepairTarget]
     */
    @GET("mapi/v1/maint/desk/target")
    suspend fun maintFieldTarget(@Query("code") code: kotlin.String, @Query("location") location: kotlin.Boolean? = false, @Query("occurredAt") occurredAt: java.time.OffsetDateTime? = null): Response<RepairTarget>

}
