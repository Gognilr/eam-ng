package com.plant.eam.project.web;

import com.plant.eam.contractor.api.ProjectAdmissionApi.Identity;
import com.plant.eam.iam.api.MobileIdentityApi;
import com.plant.eam.project.api.ProjectModel.*;
import com.plant.eam.project.app.*;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import java.util.*;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.*;

@RestController
@Tag(name = "inspection")
@PreAuthorize("hasAuthority('project:project:view')")
public class ProjectFieldController {
    private static final String ROOT = "/mapi/v1/project/projects";
    private final Engineering desk;
    private final FieldSigning signing;
    private final MobileIdentityApi mobile;

    public ProjectFieldController(
            Engineering desk, FieldSigning signing, MobileIdentityApi mobile) {
        this.desk = desk;
        this.signing = signing;
        this.mobile = mobile;
    }

    private void device() {
        if (mobile.currentTerminal() == null || !mobile.currentUserWithinTerminalScope())
            throw new com.plant.eam.common.api.BizException(
                    com.plant.eam.common.CommonErrors.ACCESS_DENIED);
    }

    @GetMapping(ROOT)
    @Operation(operationId = "inspection_projects", summary = "本人范围内的现场项目")
    public ProjectBoard list() {
        device();
        return desk.board();
    }

    @GetMapping(ROOT + "/{id}")
    @Operation(operationId = "inspection_projectView", summary = "查看交底、验收和现场原件")
    public ProjectView view(@PathVariable UUID id) {
        device();
        return desk.view(id);
    }

    @PostMapping(ROOT + "/{id}/actions/{action}")
    @Operation(operationId = "inspection_projectAction", summary = "填报工程进度和报验")
    public ProjectView act(
            @PathVariable UUID id,
            @PathVariable String action,
            @RequestHeader("Idempotency-Key") UUID key,
            @RequestBody ProjectCommand input) {
        device();
        return desk.act(id, action, key, input);
    }

    public record ProjectScan(UUID target, UUID person, String code) {
        public String toString() {
            return "准入核验";
        }
    }

    public record ProjectSignature(UUID op, FieldInk intent, String code) {
        public String toString() {
            return "现场签认";
        }
    }

    @PostMapping(ROOT + "/{id}/pass")
    @Operation(operationId = "inspection_projectPass", summary = "扫准入证核对签认人与照片")
    public Identity pass(@PathVariable UUID id, @RequestBody ProjectScan input) {
        device();
        return signing.inspect(id, input.target(), input.person(), input.code());
    }

    @PostMapping(ROOT + "/{id}/sign")
    @Operation(operationId = "inspection_projectSign", summary = "现场手写签认")
    public ProjectView sign(@PathVariable UUID id, @RequestBody ProjectSignature input) {
        device();
        return desk.view(signing.sign(id, input.op(), input.intent(), input.code()));
    }

    @org.springframework.beans.factory.annotation.Autowired private TurnaroundDesk turnaround;

    @GetMapping(ROOT + "/{id}/site")
    @Operation(operationId = "inspection_projectSite", summary = "本人日报、盲板和审查清单")
    public com.plant.eam.project.api.Turnaround.SiteWindow site(@PathVariable UUID id) {
        device();
        return turnaround.field(id);
    }

    @PostMapping(ROOT + "/{id}/site/actions/{action}")
    @Operation(operationId = "inspection_projectRecord", summary = "现场记录与原件回读")
    public com.plant.eam.project.api.Turnaround.SiteWindow record(
            @PathVariable UUID id,
            @PathVariable String action,
            @RequestHeader("Idempotency-Key") UUID key,
            @RequestBody com.plant.eam.project.api.Turnaround.SiteNote input) {
        device();
        return turnaround.record(id, action, key, input);
    }
}
