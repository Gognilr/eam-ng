package com.plant.eam.inspection.web;

import com.plant.eam.inspection.api.FieldModel.*;
import com.plant.eam.inspection.api.SwitchModel.*;
import com.plant.eam.inspection.app.*;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import java.util.*;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.*;

@RestController
@Tag(name = "inspection")
public class InspectionFieldController {
    private final FieldDesk desk;
    private final CareService care;
    private final SwitchService switches;

    public InspectionFieldController(FieldDesk desk, CareService care, SwitchService switches) {
        this.desk = desk;
        this.care = care;
        this.switches = switches;
    }

    @GetMapping("/api/v1/inspection/tasks/{id}/switch")
    @PreAuthorize("hasAuthority('inspection:task:view')")
    @Operation(operationId = "inspection_switchOriginal", summary = "读取两台原实物和实际操作回执")
    public SwitchTask switchOriginal(@PathVariable UUID id) {
        return switches.original(id);
    }

    @GetMapping("/mapi/v1/inspection/switches")
    @PreAuthorize("hasAuthority('inspection:task:execute')")
    @Operation(operationId = "inspection_switchWindow", summary = "当前切换任务整窗替换")
    public List<SwitchTask> switchWindow() {
        return switches.window();
    }

    @PostMapping("/mapi/v1/inspection/switches/{id}/actions/complete")
    @PreAuthorize("hasAuthority('inspection:task:execute')")
    @Operation(operationId = "inspection_switchComplete", summary = "核实原安装和状态后同事务登记两台启停")
    public SwitchTask switchComplete(
            @PathVariable UUID id,
            @Valid @RequestBody SwitchCommand body,
            @RequestHeader("Idempotency-Key") UUID key) {
        return switches.complete(id, body, key);
    }

    @PostMapping("/api/v1/inspection/special-templates")
    @PreAuthorize("hasAuthority('inspection:special:edit')")
    @Operation(operationId = "inspection_createSpecialTemplate", summary = "保存专项模板")
    public FieldResult createSpecialTemplate(
            @Valid @RequestBody SpecialTemplateInput body,
            @RequestHeader("Idempotency-Key") UUID key) {
        return desk.create(body, key);
    }

    @PostMapping("/api/v1/inspection/special-templates/{id}/actions/issue")
    @PreAuthorize("hasAuthority('inspection:special:issue')")
    @Operation(operationId = "inspection_issueSpecial", summary = "按责任单位下发专项检查")
    public FieldResult issueSpecial(
            @PathVariable UUID id,
            @Valid @RequestBody SpecialIssue body,
            @RequestHeader("Idempotency-Key") UUID key) {
        return desk.issue(id, body, key);
    }

    @PostMapping("/api/v1/inspection/special-checks/{id}/actions/close")
    @PreAuthorize("hasAuthority('inspection:special:issue')")
    @Operation(operationId = "inspection_closeSpecial", summary = "核对全部子任务后结束专项检查")
    public FieldResult closeSpecial(
            @PathVariable UUID id,
            @RequestParam int version,
            @RequestHeader("Idempotency-Key") UUID key) {
        return desk.close(id, version, key);
    }

    @PostMapping("/api/v1/inspection/care-units")
    @PreAuthorize("hasAuthority('inspection:care:edit')")
    @Operation(operationId = "inspection_saveCare", summary = "按原实物和版本保存五方小组")
    public FieldResult saveCare(
            @Valid @RequestBody CareTeamInput body, @RequestHeader("Idempotency-Key") UUID key) {
        return care.save(body, key);
    }

    @GetMapping("/api/v1/inspection/care-records/template")
    @PreAuthorize("hasAuthority('inspection:care:record')")
    @Operation(operationId = "inspection_careTemplate", summary = "下载特护参数模板")
    public org.springframework.http.ResponseEntity<byte[]> careTemplate() {
        return org.springframework.http.ResponseEntity.ok()
                .header("Content-Disposition", "attachment; filename=INSP_CARE_XLS.xlsx")
                .body(care.template());
    }

    @PostMapping("/api/v1/inspection/care-units/{id}/actions/preview")
    @PreAuthorize("hasAuthority('inspection:care:record')")
    @Operation(operationId = "inspection_carePreview", summary = "INSP_CARE_XLS 按原参考位号逐行预检")
    public List<CareImportRow> carePreview(@PathVariable UUID id, @RequestBody byte[] data) {
        return care.preview(id, data);
    }

    @GetMapping("/api/v1/inspection/special-checks")
    @PreAuthorize(
            "hasAuthority('inspection:task:execute') or hasAuthority('inspection:special:edit') or hasAuthority('inspection:special:issue') or hasAuthority('inspection:special:view')")
    @Operation(operationId = "inspection_specialDesk", summary = "原单位清单和授权进度")
    public InspectionDesk specialDesk() {
        return desk.desk(false);
    }

    @PostMapping("/api/v1/inspection/special-subtasks/{id}/actions/record")
    @PreAuthorize("hasAuthority('inspection:task:execute')")
    @Operation(operationId = "inspection_specialRecord", summary = "现场逐项登记结果及照片")
    public FieldResult specialRecord(
            @PathVariable UUID id,
            @Valid @RequestBody SpecialInput body,
            @RequestHeader("Idempotency-Key") UUID key) {
        return desk.record(false, id, body, key);
    }

    @GetMapping("/api/v1/inspection/care-units")
    @PreAuthorize("hasAuthority('inspection:care:edit') or hasAuthority('inspection:care:record')")
    @Operation(operationId = "inspection_careDesk", summary = "特护参数及联合检查原件")
    public InspectionDesk careDesk() {
        return care.list(false);
    }

    @PostMapping("/api/v1/inspection/care-units/{id}/actions/record")
    @PreAuthorize("hasAuthority('inspection:care:record')")
    @Operation(operationId = "inspection_careRecord", summary = "批量核齐并登记本次特护")
    public FieldResult careRecord(
            @PathVariable UUID id,
            @Valid @RequestBody CareInput body,
            @RequestHeader("Idempotency-Key") UUID key) {
        return care.record(false, id, body, key);
    }

    @GetMapping("/mapi/v1/inspection/special-checks")
    @PreAuthorize(
            "hasAuthority('inspection:task:execute') or hasAuthority('inspection:special:edit') or hasAuthority('inspection:special:issue') or hasAuthority('inspection:special:view')")
    @Operation(operationId = "inspection_mspecialDesk", summary = "原单位清单和授权进度")
    public InspectionDesk mspecialDesk() {
        return desk.desk(true);
    }

    @PostMapping("/mapi/v1/inspection/special-subtasks/{id}/actions/record")
    @PreAuthorize("hasAuthority('inspection:task:execute')")
    @Operation(operationId = "inspection_mspecialRecord", summary = "现场逐项登记结果及照片")
    public FieldResult mspecialRecord(
            @PathVariable UUID id,
            @Valid @RequestBody SpecialInput body,
            @RequestHeader("Idempotency-Key") UUID key) {
        return desk.record(true, id, body, key);
    }

    @GetMapping("/mapi/v1/inspection/care-units")
    @PreAuthorize("hasAuthority('inspection:care:edit') or hasAuthority('inspection:care:record')")
    @Operation(operationId = "inspection_mcareDesk", summary = "特护参数及联合检查原件")
    public InspectionDesk mcareDesk() {
        return care.list(true);
    }

    @PostMapping("/mapi/v1/inspection/care-units/{id}/actions/record")
    @PreAuthorize("hasAuthority('inspection:care:record')")
    @Operation(operationId = "inspection_mcareRecord", summary = "批量核齐并登记本次特护")
    public FieldResult mcareRecord(
            @PathVariable UUID id,
            @Valid @RequestBody CareInput body,
            @RequestHeader("Idempotency-Key") UUID key) {
        return care.record(true, id, body, key);
    }
}
