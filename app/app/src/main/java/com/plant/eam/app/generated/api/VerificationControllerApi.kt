package com.plant.eam.app.generated.api

import com.plant.eam.app.generated.infrastructure.CollectionFormats.*
import retrofit2.http.*
import retrofit2.Response
import okhttp3.RequestBody
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

import com.plant.eam.app.generated.model.VerificationMobileView
import com.plant.eam.app.generated.model.VerificationTargetView

interface VerificationControllerApi {
    /**
     * GET mapi/v1/asset/verify-records/{entityId}
     * 原人原机读取现场草稿或已提交核对进度
     *
     * Responses:
     *  - 200: OK
     *
     * @param entityId
     * @return [VerificationMobileView]
     */
    @GET("mapi/v1/asset/verify-records/{entityId}")
    suspend fun assetVerifyRecordMine(@Path("entityId") entityId: java.util.UUID): Response<VerificationMobileView>

    /**
     * GET mapi/v1/asset/verify-target
     * 现场终端按单码读取当前有权核对的实物或位置
     *
     * Responses:
     *  - 200: OK
     *
     * @param content
     * @return [VerificationTargetView]
     */
    @GET("mapi/v1/asset/verify-target")
    suspend fun assetVerifyTargetGet(@Query("content") content: kotlin.String): Response<VerificationTargetView>

}
