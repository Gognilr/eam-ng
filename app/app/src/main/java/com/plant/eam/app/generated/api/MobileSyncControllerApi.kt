package com.plant.eam.app.generated.api

import com.plant.eam.app.generated.infrastructure.CollectionFormats.*
import retrofit2.http.*
import retrofit2.Response
import okhttp3.RequestBody
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

import com.plant.eam.app.generated.model.PullResult
import com.plant.eam.app.generated.model.PushResult
import com.plant.eam.app.generated.model.SyncDeviceStatusRequest
import com.plant.eam.app.generated.model.SyncPullRequest
import com.plant.eam.app.generated.model.SyncPushRequest

interface MobileSyncControllerApi {
    /**
     * POST mapi/v1/sync/pull
     * 
     * 
     * Responses:
     *  - 200: OK
     *
     * @param syncPullRequest 
     * @return [PullResult]
     */
    @POST("mapi/v1/sync/pull")
    suspend fun pull(@Body syncPullRequest: SyncPullRequest): Response<PullResult>

    /**
     * POST mapi/v1/sync/push
     * 
     * 
     * Responses:
     *  - 200: OK
     *
     * @param syncPushRequest 
     * @return [PushResult]
     */
    @POST("mapi/v1/sync/push")
    suspend fun push(@Body syncPushRequest: SyncPushRequest): Response<PushResult>

    /**
     * POST mapi/v1/sync/status
     * 
     * 
     * Responses:
     *  - 200: OK
     *
     * @param syncDeviceStatusRequest 
     * @return [Unit]
     */
    @POST("mapi/v1/sync/status")
    suspend fun status(@Body syncDeviceStatusRequest: SyncDeviceStatusRequest): Response<Unit>

}
