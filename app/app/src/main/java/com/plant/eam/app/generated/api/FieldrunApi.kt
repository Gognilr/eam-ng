package com.plant.eam.app.generated.api

import com.plant.eam.app.generated.infrastructure.CollectionFormats.*
import retrofit2.http.*
import retrofit2.Response
import okhttp3.RequestBody
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

import com.plant.eam.app.generated.model.FieldRun
import com.plant.eam.app.generated.model.RunEventCreate
import com.plant.eam.app.generated.model.RunEventView

interface FieldrunApi {
    /**
     * GET mapi/v1/asset/run-events
     * 按编码核实实物和启停原件
     *
     * Responses:
     *  - 200: OK
     *
     * @param code
     * @return [FieldRun]
     */
    @GET("mapi/v1/asset/run-events")
    suspend fun fieldrunLookup(@Query("code") code: kotlin.String): Response<FieldRun>

    /**
     * POST mapi/v1/asset/run-events
     * 有权受控终端登记启停
     *
     * Responses:
     *  - 200: OK
     *
     * @param idempotencyKey
     * @param runEventCreate
     * @return [RunEventView]
     */
    @POST("mapi/v1/asset/run-events")
    suspend fun fieldrunRecord(@Header("Idempotency-Key") idempotencyKey: java.util.UUID, @Body runEventCreate: RunEventCreate): Response<RunEventView>

}
