package com.plant.eam.app.generated.api

import com.plant.eam.app.generated.infrastructure.CollectionFormats.*
import retrofit2.http.*
import retrofit2.Response
import okhttp3.RequestBody
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

import com.plant.eam.app.generated.model.AnomalyThumbnail
import com.plant.eam.app.generated.model.HazardDecision
import com.plant.eam.app.generated.model.HazardDesk
import com.plant.eam.app.generated.model.HazardFieldInput
import com.plant.eam.app.generated.model.HazardHistory
import com.plant.eam.app.generated.model.HazardReceipt
import com.plant.eam.app.generated.model.HazardReport
import com.plant.eam.app.generated.model.HazardTools

interface HazardApi {
    /**
     * POST mapi/v1/hazard/hazards/{id}/actions/{action}
     * 原核实人按版本办理
     *
     * Responses:
     *  - 200: OK
     *
     * @param id
     * @param action
     * @param idempotencyKey
     * @param hazardDecision
     * @return [HazardReceipt]
     */
    @POST("mapi/v1/hazard/hazards/{id}/actions/{action}")
    suspend fun hazardMdecide(@Path("id") id: java.util.UUID, @Path("action") action: kotlin.String, @Header("Idempotency-Key") idempotencyKey: java.util.UUID, @Body hazardDecision: HazardDecision): Response<HazardReceipt>

    /**
     * POST mapi/v1/hazard/governance/{id}/actions/{action}
     * 办理隐患并保留原号
     *
     * Responses:
     *  - 200: OK
     *
     * @param id
     * @param action
     * @param idempotencyKey
     * @param hazardFieldInput
     * @return [HazardReceipt]
     */
    @POST("mapi/v1/hazard/governance/{id}/actions/{action}")
    suspend fun hazardMgovern(@Path("id") id: java.util.UUID, @Path("action") action: kotlin.String, @Header("Idempotency-Key") idempotencyKey: java.util.UUID, @Body hazardFieldInput: HazardFieldInput): Response<HazardReceipt>

    /**
     * GET mapi/v1/hazard/hazards
     * 核实工作台
     *
     * Responses:
     *  - 200: OK
     *
     * @return [HazardDesk]
     */
    @GET("mapi/v1/hazard/hazards")
    suspend fun hazardMhazards(): Response<HazardDesk>

    /**
     * GET mapi/v1/hazard/hazards/{id}
     * 隐患治理记录和对账
     *
     * Responses:
     *  - 200: OK
     *
     * @param id
     * @return [HazardHistory]
     */
    @GET("mapi/v1/hazard/hazards/{id}")
    suspend fun hazardMhistory(@Path("id") id: java.util.UUID): Response<HazardHistory>

    /**
     * GET mapi/v1/hazard/my-reports
     * 本人实名初报及进度
     *
     * Responses:
     *  - 200: OK
     *
     * @return [HazardDesk]
     */
    @GET("mapi/v1/hazard/my-reports")
    suspend fun hazardMmine(): Response<HazardDesk>

    /**
     * GET mapi/v1/hazard/hazards/{id}/photos/{fileId}
     * 在当前范围核对整改前后照片
     *
     * Responses:
     *  - 200: OK
     *
     * @param id
     * @param fileId
     * @return [AnomalyThumbnail]
     */
    @GET("mapi/v1/hazard/hazards/{id}/photos/{fileId}")
    suspend fun hazardMphoto(@Path("id") id: java.util.UUID, @Path("fileId") fileId: java.util.UUID): Response<AnomalyThumbnail>

    /**
     * POST mapi/v1/hazard/hazards
     * 实名初报或转入异常原件
     *
     * Responses:
     *  - 200: OK
     *
     * @param idempotencyKey
     * @param hazardReport
     * @return [HazardReceipt]
     */
    @POST("mapi/v1/hazard/hazards")
    suspend fun hazardMreport(@Header("Idempotency-Key") idempotencyKey: java.util.UUID, @Body hazardReport: HazardReport): Response<HazardReceipt>

    /**
     * GET mapi/v1/hazard/tools
     * 本人积分、治理选项与外部检查
     *
     * Responses:
     *  - 200: OK
     *
     * @return [HazardTools]
     */
    @GET("mapi/v1/hazard/tools")
    suspend fun hazardMtools(): Response<HazardTools>

}
