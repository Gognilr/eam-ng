package com.plant.eam.app.generated.api

import com.plant.eam.app.generated.infrastructure.CollectionFormats.*
import retrofit2.http.*
import retrofit2.Response
import okhttp3.RequestBody
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

import com.plant.eam.app.generated.model.CompanyList
import com.plant.eam.app.generated.model.ConsentForm
import com.plant.eam.app.generated.model.Course
import com.plant.eam.app.generated.model.Dossier
import com.plant.eam.app.generated.model.ExamResult
import com.plant.eam.app.generated.model.GateReceipt
import com.plant.eam.app.generated.model.GateWindow
import com.plant.eam.app.generated.model.GateWrite
import com.plant.eam.app.generated.model.IdentityCheck
import com.plant.eam.app.generated.model.NoticeList
import com.plant.eam.app.generated.model.Portrait
import com.plant.eam.app.generated.model.Registration
import com.plant.eam.app.generated.model.RegistrationReceipt
import com.plant.eam.app.generated.model.SchemeList
import com.plant.eam.app.generated.model.Sitting
import com.plant.eam.app.generated.model.SittingList
import com.plant.eam.app.generated.model.StartExam
import com.plant.eam.app.generated.model.Submission
import com.plant.eam.app.generated.model.TerminalRights

interface MobileContractorApi {
    /**
     * GET mapi/v1/contractor/companies
     * 可见单位名录
     *
     * Responses:
     *  - 200: OK
     *
     * @return [CompanyList]
     */
    @GET("mapi/v1/contractor/companies")
    suspend fun mobileContractorCompanies(): Response<CompanyList>

    /**
     * POST mapi/v1/contractor/consents
     * 现场手写告知同意
     *
     * Responses:
     *  - 200: OK
     *
     * @param consentForm
     * @return [RegistrationReceipt]
     */
    @POST("mapi/v1/contractor/consents")
    suspend fun mobileContractorConsent(@Body consentForm: ConsentForm): Response<RegistrationReceipt>

    /**
     * GET mapi/v1/contractor/exam-schemes/{id}/course
     * 原版课件
     *
     * Responses:
     *  - 200: OK
     *
     * @param id
     * @return [Course]
     */
    @GET("mapi/v1/contractor/exam-schemes/{id}/course")
    suspend fun mobileContractorCourse(@Path("id") id: java.util.UUID): Response<Course>

    /**
     * GET mapi/v1/contractor/companies/{id}
     * 单位及人员档案
     *
     * Responses:
     *  - 200: OK
     *
     * @param id
     * @return [Dossier]
     */
    @GET("mapi/v1/contractor/companies/{id}")
    suspend fun mobileContractorDossier(@Path("id") id: java.util.UUID): Response<Dossier>

    /**
     * POST mapi/v1/contractor/persons
     * 按本次同意建档
     *
     * Responses:
     *  - 200: OK
     *
     * @param registration
     * @return [RegistrationReceipt]
     */
    @POST("mapi/v1/contractor/persons")
    suspend fun mobileContractorEnroll(@Body registration: Registration): Response<RegistrationReceipt>

    /**
     * POST mapi/v1/contractor/gate/record
     * 按原号同步人员和逐行物资核验
     *
     * Responses:
     *  - 200: OK
     *
     * @param gateWrite
     * @return [GateReceipt]
     */
    @POST("mapi/v1/contractor/gate/record")
    suspend fun mobileContractorGateRecord(@Body gateWrite: GateWrite): Response<GateReceipt>

    /**
     * GET mapi/v1/contractor/gate/window
     * 按原人原机替换门卫核验缓存
     *
     * Responses:
     *  - 200: OK
     *
     * @return [GateWindow]
     */
    @GET("mapi/v1/contractor/gate/window")
    suspend fun mobileContractorGateWindow(): Response<GateWindow>

    /**
     * GET mapi/v1/contractor/notices
     * 受控告知原件
     *
     * Responses:
     *  - 200: OK
     *
     * @return [NoticeList]
     */
    @GET("mapi/v1/contractor/notices")
    suspend fun mobileContractorNotices(): Response<NoticeList>

    /**
     * GET mapi/v1/contractor/passes/verify
     * 门卫在线核验准入证
     *
     * Responses:
     *  - 200: OK
     *
     * @param token
     * @return [GateWindow]
     */
    @GET("mapi/v1/contractor/passes/verify")
    suspend fun mobileContractorPassVerify(@Query("token") token: java.util.UUID): Response<GateWindow>

    /**
     * GET mapi/v1/contractor/exams/pending
     * 本机未交原卷
     *
     * Responses:
     *  - 200: OK
     *
     * @return [SittingList]
     */
    @GET("mapi/v1/contractor/exams/pending")
    suspend fun mobileContractorPending(): Response<SittingList>

    /**
     * GET mapi/v1/contractor/rights
     * 本终端允许的实名与培训任务
     *
     * Responses:
     *  - 200: OK
     *
     * @return [TerminalRights]
     */
    @GET("mapi/v1/contractor/rights")
    suspend fun mobileContractorRights(): Response<TerminalRights>

    /**
     * GET mapi/v1/contractor/exam-schemes
     * 培训方案
     *
     * Responses:
     *  - 200: OK
     *
     * @return [SchemeList]
     */
    @GET("mapi/v1/contractor/exam-schemes")
    suspend fun mobileContractorSchemes(): Response<SchemeList>

    /**
     * POST mapi/v1/contractor/exams/start
     * 实名在线组卷
     *
     * Responses:
     *  - 200: OK
     *
     * @param startExam
     * @return [Sitting]
     */
    @POST("mapi/v1/contractor/exams/start")
    suspend fun mobileContractorStart(@Body startExam: StartExam): Response<Sitting>

    /**
     * POST mapi/v1/contractor/exams/{id}/actions/submit
     * 交卷和幂等判分
     *
     * Responses:
     *  - 200: OK
     *
     * @param id
     * @param submission
     * @return [ExamResult]
     */
    @POST("mapi/v1/contractor/exams/{id}/actions/submit")
    suspend fun mobileContractorSubmit(@Path("id") id: java.util.UUID, @Body submission: Submission): Response<ExamResult>

    /**
     * POST mapi/v1/contractor/persons/{id}/actions/verify
     * 监考人核身
     *
     * Responses:
     *  - 200: OK
     *
     * @param id
     * @param identityCheck
     * @return [Portrait]
     */
    @POST("mapi/v1/contractor/persons/{id}/actions/verify")
    suspend fun mobileContractorVerify(@Path("id") id: java.util.UUID, @Body identityCheck: IdentityCheck): Response<Portrait>

}
