package com.plant.eam.app.generated.api

import com.plant.eam.app.generated.infrastructure.CollectionFormats.*
import retrofit2.http.*
import retrofit2.Response
import okhttp3.RequestBody
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

import com.plant.eam.app.generated.model.ArchiveDrawingEdition
import com.plant.eam.app.generated.model.Edition
import com.plant.eam.app.generated.model.HelpList
import com.plant.eam.app.generated.model.PmOriginal
import com.plant.eam.app.generated.model.ReadReceipt
import com.plant.eam.app.generated.model.ReadingList
import com.plant.eam.app.generated.model.SearchPage
import com.plant.eam.app.generated.model.SourceMedia

interface MobileKnowledgeApi {
    /**
     * GET mapi/v1/knowledge/my-reading
     * 本人待读
     *
     * Responses:
     *  - 200: OK
     *
     * @return [ReadingList]
     */
    @GET("mapi/v1/knowledge/my-reading")
    suspend fun mobileKnowledgeAssigned(): Response<ReadingList>

    /**
     * POST mapi/v1/knowledge/release-notes/{id}/actions/mark-read
     * 关闭版本说明
     *
     * Responses:
     *  - 200: OK
     *
     * @param id
     * @return [ReadReceipt]
     */
    @POST("mapi/v1/knowledge/release-notes/{id}/actions/mark-read")
    suspend fun mobileKnowledgeDismiss(@Path("id") id: java.util.UUID): Response<ReadReceipt>

    /**
     * GET mapi/v1/knowledge/drawings/{id}
     * 现场在线查阅原图版本
     *
     * Responses:
     *  - 200: OK
     *
     * @param id
     * @return [ArchiveDrawingEdition]
     */
    @GET("mapi/v1/knowledge/drawings/{id}")
    suspend fun mobileKnowledgeDrawing(@Path("id") id: java.util.UUID): Response<ArchiveDrawingEdition>

    /**
     * GET mapi/v1/knowledge/drawings/{id}/media
     * 在线读取本版图纸 PDF
     *
     * Responses:
     *  - 200: OK
     *
     * @param id
     * @return [SourceMedia]
     */
    @GET("mapi/v1/knowledge/drawings/{id}/media")
    suspend fun mobileKnowledgeDrawingMedia(@Path("id") id: java.util.UUID): Response<SourceMedia>

    /**
     * GET mapi/v1/knowledge/drawings
     * 现场按实物或位置反查
     *
     * Responses:
     *  - 200: OK
     *
     * @param equipmentId  (optional)
     * @param locationId  (optional)
     * @return [kotlin.collections.List<ArchiveDrawingEdition>]
     */
    @GET("mapi/v1/knowledge/drawings")
    suspend fun mobileKnowledgeDrawings(@Query("equipmentId") equipmentId: java.util.UUID? = null, @Query("locationId") locationId: java.util.UUID? = null): Response<kotlin.collections.List<ArchiveDrawingEdition>>

    /**
     * GET mapi/v1/knowledge/help
     * 当前页面帮助
     *
     * Responses:
     *  - 200: OK
     *
     * @param page
     * @return [HelpList]
     */
    @GET("mapi/v1/knowledge/help")
    suspend fun mobileKnowledgeHelp(@Query("page") page: kotlin.String): Response<HelpList>

    /**
     * GET mapi/v1/knowledge/documents/{id}/media
     * 核权后回读受控原件
     *
     * Responses:
     *  - 200: OK
     *
     * @param id
     * @return [SourceMedia]
     */
    @GET("mapi/v1/knowledge/documents/{id}/media")
    suspend fun mobileKnowledgeMedia(@Path("id") id: java.util.UUID): Response<SourceMedia>

    /**
     * GET mapi/v1/knowledge/documents/{id}
     * 原版及可办动作
     *
     * Responses:
     *  - 200: OK
     *
     * @param id
     * @return [Edition]
     */
    @GET("mapi/v1/knowledge/documents/{id}")
    suspend fun mobileKnowledgeOriginal(@Path("id") id: java.util.UUID): Response<Edition>

    /**
     * GET mapi/v1/pm/procedures/{id}
     * 在本人终端读取已投递规程版本
     *
     * Responses:
     *  - 200: OK
     *
     * @param id
     * @return [PmOriginal]
     */
    @GET("mapi/v1/pm/procedures/{id}")
    suspend fun mobileKnowledgeProcedure(@Path("id") id: java.util.UUID): Response<PmOriginal>

    /**
     * POST mapi/v1/knowledge/read-campaigns/{id}/actions/{action}
     * 阅读原版与确认
     *
     * Responses:
     *  - 200: OK
     *
     * @param id
     * @param action
     * @return [ReadReceipt]
     */
    @POST("mapi/v1/knowledge/read-campaigns/{id}/actions/{action}")
    suspend fun mobileKnowledgeRead(@Path("id") id: java.util.UUID, @Path("action") action: kotlin.String): Response<ReadReceipt>

    /**
     * GET mapi/v1/knowledge/search
     * 按当前权限查询资料与故障案例
     *
     * Responses:
     *  - 200: OK
     *
     * @param q
     * @param page
     * @return [SearchPage]
     */
    @GET("mapi/v1/knowledge/search")
    suspend fun mobileKnowledgeSearch(@Query("q") q: kotlin.String, @Query("page") page: kotlin.Int): Response<SearchPage>

    /**
     * GET mapi/v1/knowledge/release-notes/unread
     * 当前版本说明
     *
     * Responses:
     *  - 200: OK
     *
     * @return [HelpList]
     */
    @GET("mapi/v1/knowledge/release-notes/unread")
    suspend fun mobileKnowledgeUnread(): Response<HelpList>

}
