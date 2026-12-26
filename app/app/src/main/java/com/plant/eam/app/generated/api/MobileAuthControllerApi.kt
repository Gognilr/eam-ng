package com.plant.eam.app.generated.api

import com.plant.eam.app.generated.infrastructure.CollectionFormats.*
import retrofit2.http.*
import retrofit2.Response
import okhttp3.RequestBody
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

import com.plant.eam.app.generated.model.CurrentUser
import com.plant.eam.app.generated.model.IamMobileChangePasswordRequest
import com.plant.eam.app.generated.model.IamMobilePasswordLoginRequest
import com.plant.eam.app.generated.model.IamMobileQuickLoginRequest
import com.plant.eam.app.generated.model.IamMobileRefreshRequest
import com.plant.eam.app.generated.model.IamMobileTokenResponse

interface MobileAuthControllerApi {
    /**
     * POST mapi/v1/iam/auth/change-password
     * 
     * 
     * Responses:
     *  - 200: OK
     *
     * @param iamMobileChangePasswordRequest 
     * @return [Unit]
     */
    @POST("mapi/v1/iam/auth/change-password")
    suspend fun changePassword(@Body iamMobileChangePasswordRequest: IamMobileChangePasswordRequest): Response<Unit>

    /**
     * POST mapi/v1/iam/auth/login
     * 
     * 
     * Responses:
     *  - 200: OK
     *
     * @param iamMobilePasswordLoginRequest 
     * @return [IamMobileTokenResponse]
     */
    @POST("mapi/v1/iam/auth/login")
    suspend fun login(@Body iamMobilePasswordLoginRequest: IamMobilePasswordLoginRequest): Response<IamMobileTokenResponse>

    /**
     * POST mapi/v1/iam/auth/logout
     * 
     * 
     * Responses:
     *  - 200: OK
     *
     * @return [Unit]
     */
    @POST("mapi/v1/iam/auth/logout")
    suspend fun logout(): Response<Unit>

    /**
     * GET mapi/v1/iam/auth/me
     * 
     * 
     * Responses:
     *  - 200: OK
     *
     * @return [CurrentUser]
     */
    @GET("mapi/v1/iam/auth/me")
    suspend fun me(): Response<CurrentUser>

    /**
     * POST mapi/v1/iam/auth/quick-login
     * 
     * 
     * Responses:
     *  - 200: OK
     *
     * @param iamMobileQuickLoginRequest 
     * @return [IamMobileTokenResponse]
     */
    @POST("mapi/v1/iam/auth/quick-login")
    suspend fun quickLogin(@Body iamMobileQuickLoginRequest: IamMobileQuickLoginRequest): Response<IamMobileTokenResponse>

    /**
     * POST mapi/v1/iam/auth/refresh
     * 
     * 
     * Responses:
     *  - 200: OK
     *
     * @param iamMobileRefreshRequest 
     * @return [IamMobileTokenResponse]
     */
    @POST("mapi/v1/iam/auth/refresh")
    suspend fun refresh(@Body iamMobileRefreshRequest: IamMobileRefreshRequest): Response<IamMobileTokenResponse>

}
