package com.plant.eam.app.generated.api

import com.plant.eam.app.generated.infrastructure.CollectionFormats.*
import retrofit2.http.*
import retrofit2.Response
import okhttp3.RequestBody
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

import com.plant.eam.app.generated.model.FileInfo
import com.plant.eam.app.generated.model.FileUploadInitRequest
import com.plant.eam.app.generated.model.FileUploadSessionView

interface FileUploadControllerApi {
    /**
     * POST mapi/v1/file/uploads/{fileId}/complete
     * 
     * 
     * Responses:
     *  - 200: OK
     *
     * @param fileId 
     * @return [FileInfo]
     */
    @POST("mapi/v1/file/uploads/{fileId}/complete")
    suspend fun complete1(@Path("fileId") fileId: java.util.UUID): Response<FileInfo>

    /**
     * POST mapi/v1/file/uploads
     * 
     * 
     * Responses:
     *  - 200: OK
     *
     * @param fileUploadInitRequest 
     * @return [FileUploadSessionView]
     */
    @POST("mapi/v1/file/uploads")
    suspend fun initialize1(@Body fileUploadInitRequest: FileUploadInitRequest): Response<FileUploadSessionView>

    /**
     * PUT mapi/v1/file/uploads/{fileId}/chunks/{number}
     * 
     * 
     * Responses:
     *  - 200: OK
     *
     * @param fileId 
     * @param number 
     * @param body 
     * @return [Unit]
     */
    @PUT("mapi/v1/file/uploads/{fileId}/chunks/{number}")
    suspend fun putChunk(@Path("fileId") fileId: java.util.UUID, @Path("number") number: kotlin.Int, @Body body: kotlin.ByteArray): Response<Unit>

}
