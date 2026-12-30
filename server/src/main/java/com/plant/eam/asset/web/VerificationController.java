package com.plant.eam.asset.web;

import com.plant.eam.asset.app.VerificationQueries;
import com.plant.eam.asset.app.VerificationQueries.*;
import com.plant.eam.common.*;
import com.plant.eam.common.api.BizException;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.Parameter;
import io.swagger.v3.oas.annotations.enums.ParameterIn;
import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.validation.Valid;
import jakarta.validation.constraints.*;
import java.util.UUID;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.*;

@RestController
@PreAuthorize("hasAuthority('asset:verify:review')")
public class VerificationController {
    private static final String RECORDS = "/api/v1/asset/verify-records";
    private final VerificationQueries service;

    public VerificationController(VerificationQueries service) {
        this.service = service;
    }

    @GetMapping(RECORDS)
    @Operation(operationId = "asset_verifyRecord_list", summary = "按范围和核对状态查询现场单")
    public PageResult<VerificationRecordView> list(
            @RequestParam(defaultValue = "1") int page,
            @RequestParam(defaultValue = "20") int size,
            @RequestParam(required = false) VerificationStatus status) {
        return service.page(page, size, status);
    }

    @GetMapping(RECORDS + "/{id}")
    @Operation(operationId = "asset_verifyRecord_get", summary = "现场差异、证据和当前可办动作")
    public VerificationRecordView get(@PathVariable UUID id) {
        return service.get(id);
    }

    public record VerificationReviewParams(
            @NotNull @PositiveOrZero Integer version, @Size(max = 300) String comment) {}

    public record VerificationCompleteParams(
            @NotNull @PositiveOrZero Integer version, @NotNull UUID reviewId) {}

    @PostMapping(RECORDS + "/{id}/actions/apply")
    @Operation(operationId = "asset_verifyRecord_apply", summary = "确认差异，重要变更整单转交原主档流程")
    public VerificationRecordView apply(
            @PathVariable UUID id, @Valid @RequestBody VerificationReviewParams body) {
        return service.act(id, body.version(), Action.APPLY, body.comment(), null);
    }

    @PostMapping(RECORDS + "/{id}/actions/reject")
    @Operation(operationId = "asset_verifyRecord_reject", summary = "附意见驳回核对记录")
    public VerificationRecordView reject(
            @PathVariable UUID id, @Valid @RequestBody VerificationReviewParams body) {
        return service.act(id, body.version(), Action.REJECT, body.comment(), null);
    }

    @PostMapping(RECORDS + "/{id}/actions/withdraw")
    @Operation(operationId = "asset_verifyRecord_withdraw", summary = "原复核人撤回关联的未办理重要申请")
    public VerificationRecordView withdraw(
            @PathVariable UUID id, @Valid @RequestBody VerificationCompleteParams body) {
        return service.act(id, body.version(), Action.WITHDRAW, null, body.reviewId());
    }

    @PostMapping(RECORDS + "/{id}/actions/complete")
    @Operation(operationId = "asset_verifyRecord_complete", summary = "原申请人按已批准原件办理")
    public VerificationRecordView complete(
            @PathVariable UUID id, @Valid @RequestBody VerificationCompleteParams body) {
        return service.act(id, body.version(), Action.COMPLETE, null, body.reviewId());
    }

    @GetMapping("/mapi/v1/asset/verify-target")
    @PreAuthorize("hasAuthority('asset:verify:submit')")
    @Operation(operationId = "asset_verifyTarget_get", summary = "现场终端按单码读取当前有权核对的实物或位置")
    @Parameter(
            name = "content",
            in = ParameterIn.QUERY,
            required = true,
            schema =
                    @Schema(
                            type = "string",
                            pattern = com.plant.eam.asset.app.AssetScanService.CONTENT))
    public VerificationTargetView target(HttpServletRequest request) {
        String[] values = request.getParameterValues("content");
        if (values == null || values.length != 1 || request.getParameterMap().size() != 1)
            throw new BizException(CommonErrors.BAD_REQUEST);
        return service.target(values[0]);
    }

    @GetMapping("/mapi/v1/asset/verify-models")
    @PreAuthorize("hasAuthority('asset:verify:submit') and hasAuthority('asset:class:view')")
    @Operation(operationId = "asset_verifyModels_list", summary = "核对原设备时仅选可见同厂同子类型号")
    public VerificationChoices models(
            @RequestParam String content, @RequestParam(defaultValue = "") String q) {
        return service.models(content, q);
    }

    @GetMapping("/mapi/v1/asset/verify-records/{entityId}")
    @PreAuthorize("hasAuthority('asset:verify:submit')")
    @Operation(operationId = "asset_verifyRecord_mine", summary = "原人原机读取现场草稿或已提交核对进度")
    public VerificationMobileView mine(@PathVariable UUID entityId) {
        return service.mine(entityId);
    }
}
