package com.plant.eam.app.generated.api

import com.plant.eam.app.generated.infrastructure.CollectionFormats.*
import retrofit2.http.*
import retrofit2.Response
import okhttp3.RequestBody
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

import com.plant.eam.app.generated.model.BindTagRequest
import com.plant.eam.app.generated.model.FieldTask
import com.plant.eam.app.generated.model.PageResultCheckpointView
import com.plant.eam.app.generated.model.TagBound

interface InspectionApi {
    /**
     * GET mapi/v1/inspection/tasks/{id}/execution
     * 读取本人本机可执行的点、适用项、上次值及动作
     *
     * Responses:
     *  - 200: OK
     *
     * @param id
     * @return [FieldTask]
     */
    @GET("mapi/v1/inspection/tasks/{id}/execution")
    suspend fun inspectionFieldTask(@Path("id") id: java.util.UUID): Response<FieldTask>

    /**
     * POST mapi/v1/inspection/checkpoints/{id}/bind-nfc
     * 在线管理员绑定受控终端所读标签
     *
     * Responses:
     *  - 200: OK
     *
     * @param id
     * @param bindTagRequest
     * @return [TagBound]
     */
    @POST("mapi/v1/inspection/checkpoints/{id}/bind-nfc")
    suspend fun inspectionNfcBind(@Path("id") id: java.util.UUID, @Body bindTagRequest: BindTagRequest): Response<TagBound>

    /**
     * GET mapi/v1/inspection/checkpoints
     * 受控终端选择可管理的打卡点
     *
     * Responses:
     *  - 200: OK
     *
     * @param q  (optional)
     * @param page  (optional, default to 1)
     * @param size  (optional, default to 20)
     * @return [PageResultCheckpointView]
     */
    @GET("mapi/v1/inspection/checkpoints")
    suspend fun inspectionNfcList(@Query("q") q: kotlin.String? = null, @Query("page") page: kotlin.Int? = 1, @Query("size") size: kotlin.Int? = 20): Response<PageResultCheckpointView>

}
