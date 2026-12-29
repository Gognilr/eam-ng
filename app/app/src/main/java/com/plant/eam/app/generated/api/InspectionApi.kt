package com.plant.eam.app.generated.api

import com.plant.eam.app.generated.infrastructure.CollectionFormats.*
import retrofit2.http.*
import retrofit2.Response
import okhttp3.RequestBody
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

import com.plant.eam.app.generated.model.AnomalyDetail
import com.plant.eam.app.generated.model.AnomalyTarget
import com.plant.eam.app.generated.model.AnomalyThumbnail
import com.plant.eam.app.generated.model.BindTagRequest
import com.plant.eam.app.generated.model.CareInput
import com.plant.eam.app.generated.model.ComplianceTask
import com.plant.eam.app.generated.model.EnergyCommand
import com.plant.eam.app.generated.model.EnergyView
import com.plant.eam.app.generated.model.FieldReading
import com.plant.eam.app.generated.model.FieldResult
import com.plant.eam.app.generated.model.FieldTask
import com.plant.eam.app.generated.model.FieldWindow
import com.plant.eam.app.generated.model.InspectionDesk
import com.plant.eam.app.generated.model.LubeInput
import com.plant.eam.app.generated.model.LubeReceipt
import com.plant.eam.app.generated.model.LubeWindow
import com.plant.eam.app.generated.model.PageResultAnomalySummary
import com.plant.eam.app.generated.model.PageResultCheckpointView
import com.plant.eam.app.generated.model.PermitCommand
import com.plant.eam.app.generated.model.PermitDeskView
import com.plant.eam.app.generated.model.PermitScan
import com.plant.eam.app.generated.model.PermitView
import com.plant.eam.app.generated.model.PmDeferral
import com.plant.eam.app.generated.model.PmDelay
import com.plant.eam.app.generated.model.ProjectBoard
import com.plant.eam.app.generated.model.ProjectCommand
import com.plant.eam.app.generated.model.ProjectIdentity
import com.plant.eam.app.generated.model.ProjectScan
import com.plant.eam.app.generated.model.ProjectSignature
import com.plant.eam.app.generated.model.ProjectView
import com.plant.eam.app.generated.model.SiteNote
import com.plant.eam.app.generated.model.SiteWindow
import com.plant.eam.app.generated.model.SpecInput
import com.plant.eam.app.generated.model.SpecReceipt
import com.plant.eam.app.generated.model.SpecWindow
import com.plant.eam.app.generated.model.SpecialInput
import com.plant.eam.app.generated.model.SwitchCommand
import com.plant.eam.app.generated.model.SwitchTask
import com.plant.eam.app.generated.model.TagBound

interface InspectionApi {
    /**
     * POST mapi/v1/specialty/tasks/{id}/actions/record
     * 实物复核、逐项记录及使用前检查
     *
     * Responses:
     *  - 200: OK
     *
     * @param id
     * @param fieldReading
     * @return [ComplianceTask]
     */
    @POST("mapi/v1/specialty/tasks/{id}/actions/record")
    suspend fun inspectionComplianceRecord(@Path("id") id: java.util.UUID, @Body fieldReading: FieldReading): Response<ComplianceTask>

    /**
     * GET mapi/v1/specialty/tasks
     * 本机责任范围内的自做任务
     *
     * Responses:
     *  - 200: OK
     *
     * @return [FieldWindow]
     */
    @GET("mapi/v1/specialty/tasks")
    suspend fun inspectionComplianceTasks(): Response<FieldWindow>

    /**
     * POST mapi/v1/specialty/energy/{id}/actions/{action}
     * 专业联系单按版本办理
     *
     * Responses:
     *  - 200: OK
     *
     * @param id
     * @param action
     * @param energyCommand
     * @return [EnergyView]
     */
    @POST("mapi/v1/specialty/energy/{id}/actions/{action}")
    suspend fun inspectionEnergyAct(@Path("id") id: java.util.UUID, @Path("action") action: kotlin.String, @Body energyCommand: EnergyCommand): Response<EnergyView>

    /**
     * GET mapi/v1/specialty/energy/{id}
     * 专业联系单详情
     *
     * Responses:
     *  - 200: OK
     *
     * @param id
     * @return [EnergyView]
     */
    @GET("mapi/v1/specialty/energy/{id}")
    suspend fun inspectionEnergyDetail(@Path("id") id: java.util.UUID): Response<EnergyView>

    /**
     * GET mapi/v1/specialty/energy
     * 专业联系单清单
     *
     * Responses:
     *  - 200: OK
     *
     * @return [kotlin.collections.List<EnergyView>]
     */
    @GET("mapi/v1/specialty/energy")
    suspend fun inspectionEnergyList(): Response<kotlin.collections.List<EnergyView>>

    /**
     * GET mapi/v1/inspection/anomalies
     * 受控终端查询可见异常和复查期限
     *
     * Responses:
     *  - 200: OK
     *
     * @param equipmentId  (optional)
     * @param status  (optional)
     * @param page  (optional, default to 1)
     * @param size  (optional, default to 20)
     * @return [PageResultAnomalySummary]
     */
    @GET("mapi/v1/inspection/anomalies")
    suspend fun inspectionFieldAnomalies(@Query("equipmentId") equipmentId: java.util.UUID? = null, @Query("status") status: kotlin.String? = null, @Query("page") page: kotlin.Int? = 1, @Query("size") size: kotlin.Int? = 20): Response<PageResultAnomalySummary>

    /**
     * GET mapi/v1/inspection/anomalies/{id}
     * 受控终端读取各次发现、分支和现场动作
     *
     * Responses:
     *  - 200: OK
     *
     * @param id
     * @return [AnomalyDetail]
     */
    @GET("mapi/v1/inspection/anomalies/{id}")
    suspend fun inspectionFieldAnomaly(@Path("id") id: java.util.UUID): Response<AnomalyDetail>

    /**
     * GET mapi/v1/inspection/anomalies/{id}/photos/{fileId}
     * 读取本人当前可见异常原件中的照片缩略图
     *
     * Responses:
     *  - 200: OK
     *
     * @param id
     * @param fileId
     * @return [AnomalyThumbnail]
     */
    @GET("mapi/v1/inspection/anomalies/{id}/photos/{fileId}")
    suspend fun inspectionFieldAnomalyPhoto(@Path("id") id: java.util.UUID, @Path("fileId") fileId: java.util.UUID): Response<AnomalyThumbnail>

    /**
     * GET mapi/v1/inspection/anomalies/target
     * 受控终端按设备编码或位置位号查上报对象
     *
     * Responses:
     *  - 200: OK
     *
     * @param code
     * @param location  (optional, default to false)
     * @return [AnomalyTarget]
     */
    @GET("mapi/v1/inspection/anomalies/target")
    suspend fun inspectionFieldAnomalyTarget(@Query("code") code: kotlin.String, @Query("location") location: kotlin.Boolean? = false): Response<AnomalyTarget>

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
     * POST mapi/v1/pm/deferrals
     * 换油延期送审
     *
     * Responses:
     *  - 200: OK
     *
     * @param pmDeferral
     * @return [PmDelay]
     */
    @POST("mapi/v1/pm/deferrals")
    suspend fun inspectionLubeDelay(@Body pmDeferral: PmDeferral): Response<PmDelay>

    /**
     * POST mapi/v1/pm/lube-tasks/{id}/actions/record
     * 复核实物标签并回写实耗
     *
     * Responses:
     *  - 200: OK
     *
     * @param id
     * @param lubeInput
     * @return [LubeReceipt]
     */
    @POST("mapi/v1/pm/lube-tasks/{id}/actions/record")
    suspend fun inspectionLubeRecord(@Path("id") id: java.util.UUID, @Body lubeInput: LubeInput): Response<LubeReceipt>

    /**
     * GET mapi/v1/pm/lube-tasks
     * 本机润滑待办
     *
     * Responses:
     *  - 200: OK
     *
     * @return [LubeWindow]
     */
    @GET("mapi/v1/pm/lube-tasks")
    suspend fun inspectionLubeTasks(): Response<LubeWindow>

    /**
     * GET mapi/v1/inspection/care-units
     * 特护参数及联合检查原件
     *
     * Responses:
     *  - 200: OK
     *
     * @return [InspectionDesk]
     */
    @GET("mapi/v1/inspection/care-units")
    suspend fun inspectionMcareDesk(): Response<InspectionDesk>

    /**
     * POST mapi/v1/inspection/care-units/{id}/actions/record
     * 批量核齐并登记本次特护
     *
     * Responses:
     *  - 200: OK
     *
     * @param id
     * @param idempotencyKey
     * @param careInput
     * @return [FieldResult]
     */
    @POST("mapi/v1/inspection/care-units/{id}/actions/record")
    suspend fun inspectionMcareRecord(@Path("id") id: java.util.UUID, @Header("Idempotency-Key") idempotencyKey: java.util.UUID, @Body careInput: CareInput): Response<FieldResult>

    /**
     * GET mapi/v1/inspection/special-checks
     * 原单位清单和授权进度
     *
     * Responses:
     *  - 200: OK
     *
     * @return [InspectionDesk]
     */
    @GET("mapi/v1/inspection/special-checks")
    suspend fun inspectionMspecialDesk(): Response<InspectionDesk>

    /**
     * POST mapi/v1/inspection/special-subtasks/{id}/actions/record
     * 现场逐项登记结果及照片
     *
     * Responses:
     *  - 200: OK
     *
     * @param id
     * @param idempotencyKey
     * @param specialInput
     * @return [FieldResult]
     */
    @POST("mapi/v1/inspection/special-subtasks/{id}/actions/record")
    suspend fun inspectionMspecialRecord(@Path("id") id: java.util.UUID, @Header("Idempotency-Key") idempotencyKey: java.util.UUID, @Body specialInput: SpecialInput): Response<FieldResult>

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

    /**
     * POST mapi/v1/permits/{id}/actions/{action}
     * 综合许可按版本办理
     *
     * Responses:
     *  - 200: OK
     *
     * @param id
     * @param action
     * @param permitCommand
     * @return [PermitView]
     */
    @POST("mapi/v1/permits/{id}/actions/{action}")
    suspend fun inspectionPermitAct(@Path("id") id: java.util.UUID, @Path("action") action: kotlin.String, @Body permitCommand: PermitCommand): Response<PermitView>

    /**
     * GET mapi/v1/permits/{id}
     * 综合许可详情
     *
     * Responses:
     *  - 200: OK
     *
     * @param id
     * @return [PermitView]
     */
    @GET("mapi/v1/permits/{id}")
    suspend fun inspectionPermitDetail(@Path("id") id: java.util.UUID): Response<PermitView>

    /**
     * POST mapi/v1/permits/{id}/pass
     * 综合许可扫证现场核人
     *
     * Responses:
     *  - 200: OK
     *
     * @param id
     * @param permitScan
     * @return [ProjectIdentity]
     */
    @POST("mapi/v1/permits/{id}/pass")
    suspend fun inspectionPermitIdentity(@Path("id") id: java.util.UUID, @Body permitScan: PermitScan): Response<ProjectIdentity>

    /**
     * GET mapi/v1/permits
     * 综合许可清单
     *
     * Responses:
     *  - 200: OK
     *
     * @return [PermitDeskView]
     */
    @GET("mapi/v1/permits")
    suspend fun inspectionPermitList(): Response<PermitDeskView>

    /**
     * POST mapi/v1/specialty/records/{id}/actions/{action}
     * 原机专业记录及原号回执
     *
     * Responses:
     *  - 200: OK
     *
     * @param id
     * @param action
     * @param specInput
     * @return [SpecReceipt]
     */
    @POST("mapi/v1/specialty/records/{id}/actions/{action}")
    suspend fun inspectionProfessionalRecord(@Path("id") id: java.util.UUID, @Path("action") action: kotlin.String, @Body specInput: SpecInput): Response<SpecReceipt>

    /**
     * GET mapi/v1/specialty/records
     * 本人专业检测和焊接任务
     *
     * Responses:
     *  - 200: OK
     *
     * @return [SpecWindow]
     */
    @GET("mapi/v1/specialty/records")
    suspend fun inspectionProfessionalTasks(): Response<SpecWindow>

    /**
     * POST mapi/v1/project/projects/{id}/actions/{action}
     * 填报工程进度和报验
     *
     * Responses:
     *  - 200: OK
     *
     * @param id
     * @param action
     * @param idempotencyKey
     * @param projectCommand
     * @return [ProjectView]
     */
    @POST("mapi/v1/project/projects/{id}/actions/{action}")
    suspend fun inspectionProjectAction(@Path("id") id: java.util.UUID, @Path("action") action: kotlin.String, @Header("Idempotency-Key") idempotencyKey: java.util.UUID, @Body projectCommand: ProjectCommand): Response<ProjectView>

    /**
     * POST mapi/v1/project/projects/{id}/pass
     * 扫准入证核对签认人与照片
     *
     * Responses:
     *  - 200: OK
     *
     * @param id
     * @param projectScan
     * @return [ProjectIdentity]
     */
    @POST("mapi/v1/project/projects/{id}/pass")
    suspend fun inspectionProjectPass(@Path("id") id: java.util.UUID, @Body projectScan: ProjectScan): Response<ProjectIdentity>

    /**
     * POST mapi/v1/project/projects/{id}/site/actions/{action}
     * 现场记录与原件回读
     *
     * Responses:
     *  - 200: OK
     *
     * @param id
     * @param action
     * @param idempotencyKey
     * @param siteNote
     * @return [SiteWindow]
     */
    @POST("mapi/v1/project/projects/{id}/site/actions/{action}")
    suspend fun inspectionProjectRecord(@Path("id") id: java.util.UUID, @Path("action") action: kotlin.String, @Header("Idempotency-Key") idempotencyKey: java.util.UUID, @Body siteNote: SiteNote): Response<SiteWindow>

    /**
     * POST mapi/v1/project/projects/{id}/sign
     * 现场手写签认
     *
     * Responses:
     *  - 200: OK
     *
     * @param id
     * @param projectSignature
     * @return [ProjectView]
     */
    @POST("mapi/v1/project/projects/{id}/sign")
    suspend fun inspectionProjectSign(@Path("id") id: java.util.UUID, @Body projectSignature: ProjectSignature): Response<ProjectView>

    /**
     * GET mapi/v1/project/projects/{id}/site
     * 本人日报、盲板和审查清单
     *
     * Responses:
     *  - 200: OK
     *
     * @param id
     * @return [SiteWindow]
     */
    @GET("mapi/v1/project/projects/{id}/site")
    suspend fun inspectionProjectSite(@Path("id") id: java.util.UUID): Response<SiteWindow>

    /**
     * GET mapi/v1/project/projects/{id}
     * 查看交底、验收和现场原件
     *
     * Responses:
     *  - 200: OK
     *
     * @param id
     * @return [ProjectView]
     */
    @GET("mapi/v1/project/projects/{id}")
    suspend fun inspectionProjectView(@Path("id") id: java.util.UUID): Response<ProjectView>

    /**
     * GET mapi/v1/project/projects
     * 本人范围内的现场项目
     *
     * Responses:
     *  - 200: OK
     *
     * @return [ProjectBoard]
     */
    @GET("mapi/v1/project/projects")
    suspend fun inspectionProjects(): Response<ProjectBoard>

    /**
     * POST mapi/v1/inspection/switches/{id}/actions/complete
     * 核实原安装和状态后同事务登记两台启停
     *
     * Responses:
     *  - 200: OK
     *
     * @param id
     * @param idempotencyKey
     * @param switchCommand
     * @return [SwitchTask]
     */
    @POST("mapi/v1/inspection/switches/{id}/actions/complete")
    suspend fun inspectionSwitchComplete(@Path("id") id: java.util.UUID, @Header("Idempotency-Key") idempotencyKey: java.util.UUID, @Body switchCommand: SwitchCommand): Response<SwitchTask>

    /**
     * GET mapi/v1/inspection/switches
     * 当前切换任务整窗替换
     *
     * Responses:
     *  - 200: OK
     *
     * @return [kotlin.collections.List<SwitchTask>]
     */
    @GET("mapi/v1/inspection/switches")
    suspend fun inspectionSwitchWindow(): Response<kotlin.collections.List<SwitchTask>>

}
