package com.plant.eam.app.generated.api

import com.plant.eam.app.generated.infrastructure.CollectionFormats.*
import retrofit2.http.*
import retrofit2.Response
import okhttp3.RequestBody
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

import com.plant.eam.app.generated.model.AssetScanView

interface AssetScanControllerApi {
    /**
     * GET mapi/v1/asset/scan
     * 本人在已认证终端按单码读取当前简卡
     * 
     * Responses:
     *  - 200: OK
     *
     * @param content 
     * @return [AssetScanView]
     */
    @GET("mapi/v1/asset/scan")
    suspend fun assetScanMobile(@Query("content") content: kotlin.String): Response<AssetScanView>

}
