package com.plant.eam.ops.web;

import com.plant.eam.ops.api.*;
import com.plant.eam.ops.app.FeedbackService;
import io.swagger.v3.oas.annotations.Operation;
import java.util.*;
import org.springframework.http.HttpStatus;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.*;

@RestController
@PreAuthorize("isAuthenticated()")
class FeedbackController {
    private final FeedbackService feedback;

    FeedbackController(FeedbackService feedback) {
        this.feedback = feedback;
    }

    @PostMapping({"/api/v1/ops/feedback", "/mapi/v1/ops/feedback"})
    @ResponseStatus(HttpStatus.CREATED)
    @Operation(operationId = "ops_feedback_submit", summary = "以可信身份提交脱敏反馈；不接受自报终端身份")
    FeedbackView submit(@RequestBody FeedbackCommand command) {
        return feedback.submit(command);
    }

    @GetMapping("/api/v1/ops/feedback/{id}")
    @Operation(operationId = "ops_feedback_get", summary = "本人或处理权限者读取反馈")
    FeedbackView detail(@PathVariable UUID id) {
        return feedback.detail(id);
    }

    @GetMapping("/api/v1/ops/feedback")
    @PreAuthorize("hasAuthority('ops:feedback:handle')")
    @Operation(operationId = "ops_feedback_list", summary = "反馈处理列表")
    List<FeedbackView> list(@RequestParam(defaultValue = "100") int limit) {
        return feedback.list(limit);
    }

    @PostMapping("/api/v1/ops/feedback/{id}/actions/{action}")
    @PreAuthorize("hasAuthority('ops:feedback:handle')")
    @Operation(operationId = "ops_feedback_handle", summary = "版本校验后执行反馈状态动作")
    FeedbackView handle(
            @PathVariable UUID id,
            @PathVariable String action,
            @RequestBody HandleRequest request) {
        return feedback.handle(id, action, request.version(), request.resolution());
    }

    @io.swagger.v3.oas.annotations.media.Schema(name = "FeedbackHandleRequest")
    record HandleRequest(int version, String resolution) {}
}
