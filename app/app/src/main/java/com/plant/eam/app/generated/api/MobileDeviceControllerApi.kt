package com.plant.eam.app.generated.api

import com.plant.eam.app.generated.infrastructure.CollectionFormats.*
import retrofit2.http.*
import retrofit2.Response
import okhttp3.RequestBody
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

import com.plant.eam.app.generated.model.EnrollmentResponse
import com.plant.eam.app.generated.model.IamDeviceEnrollRequest
import com.plant.eam.app.generated.model.IamDeviceRenewRequest

interface MobileDeviceControllerApi {
    /**
     * POST mapi/v1/iam/devices/wiped
     * 
     * 
     * Responses:
     *  - 200: OK
     *
     * @return [Unit]
     */
    @POST("mapi/v1/iam/devices/wiped")
    suspend fun confirmWiped(): Response<Unit>

    /**
     * POST mapi/v1/iam/devices/enroll
     * 
     * 
     * Responses:
     *  - 200: OK
     *
     * @param iamDeviceEnrollRequest 
     * @return [EnrollmentResponse]
     */
    @POST("mapi/v1/iam/devices/enroll")
    suspend fun enroll(@Body iamDeviceEnrollRequest: IamDeviceEnrollRequest): Response<EnrollmentResponse>

    /**
     * POST mapi/v1/iam/devices/renew
     * 
     * 
     * Responses:
     *  - 200: OK
     *
     * @param iamDeviceRenewRequest 
     * @return [EnrollmentResponse]
     */
    @POST("mapi/v1/iam/devices/renew")
    suspend fun renew(@Body iamDeviceRenewRequest: IamDeviceRenewRequest): Response<EnrollmentResponse>

}
