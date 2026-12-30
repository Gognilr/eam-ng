package com.plant.eam.submission.web;

import com.plant.eam.submission.app.*;
import com.plant.eam.submission.app.LocalSubmission.*;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import java.time.*;
import java.util.*;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.*;

@RestController
@Tag(name = "submission")
@RequestMapping("/api/v1/submission")
public class SubmissionController {

    private final LocalSubmission service;

    public SubmissionController(LocalSubmission service) {
        this.service = service;
    }

    @GetMapping("/channels")
    @PreAuthorize("hasAuthority('submission:log:view')")
    @Operation(operationId = "submission_config", summary = "本机模拟通道与映射")
    public SubmissionDesk desk() {
        return service.desk();
    }

    @PostMapping("/channels")
    @PreAuthorize("hasAuthority('submission:config:edit')")
    @Operation(operationId = "submission_channel", summary = "设置本机通道及故障模拟")
    public LocalChannel channel(@Valid @RequestBody ChannelInput input) {
        return service.channel(input);
    }

    @PostMapping("/mappings")
    @PreAuthorize("hasAuthority('submission:config:edit')")
    @Operation(operationId = "submission_mapping", summary = "登记声明式字段映射")
    public LocalMapping mapping(@Valid @RequestBody MappingInput input) {
        return service.mapping(input);
    }

    @PostMapping("/mappings/{id}/actions/preview")
    @PreAuthorize("hasAuthority('submission:config:edit')")
    @Operation(operationId = "submission_preview", summary = "原件白名单报文预览")
    public List<PreviewRow> preview(@PathVariable UUID id, @RequestBody Execute input) {
        return service.preview(id, input);
    }

    @PostMapping("/mappings/{id}/actions/run")
    @PreAuthorize("hasAuthority('submission:config:edit')")
    @Operation(operationId = "submission_run", summary = "只向进程内模拟目标提交")
    public UUID run(@PathVariable UUID id, @RequestBody Execute input) {
        return service.run(id, input);
    }

    @GetMapping("/records")
    @PreAuthorize("hasAuthority('submission:log:view')")
    @Operation(operationId = "submission_records", summary = "按当前原件范围读取批次和回执")
    public SubmissionLog records() {
        return service.history();
    }

    @PostMapping("/records/{id}/actions/{action}")
    @PreAuthorize("hasAuthority('submission:config:edit')")
    @Operation(operationId = "submission_retry", summary = "重试、挂起与恢复")
    public void change(
            @PathVariable UUID id, @PathVariable String action, @RequestParam int version) {
        service.change(id, action, version);
    }
}
