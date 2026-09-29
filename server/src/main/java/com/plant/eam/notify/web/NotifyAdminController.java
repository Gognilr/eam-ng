package com.plant.eam.notify.web;

import com.plant.eam.common.CommonErrors;
import com.plant.eam.common.api.BizException;
import com.plant.eam.common.module.ModuleNotifyEventDef;
import com.plant.eam.notify.api.NotifyAdminApi;
import com.plant.eam.notify.api.NotifyRuleCommand;
import com.plant.eam.notify.api.NotifyRuleView;
import com.plant.eam.notify.api.NotifyStats;
import com.plant.eam.notify.api.NotifyTemplateCommand;
import com.plant.eam.notify.api.NotifyTemplateView;
import io.swagger.v3.oas.annotations.Operation;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/v1/notify")
public class NotifyAdminController {

    private final NotifyAdminApi notifyAdminApi;

    public NotifyAdminController(NotifyAdminApi notifyAdminApi) {
        this.notifyAdminApi = notifyAdminApi;
    }

    @GetMapping("/events")
    @PreAuthorize("hasAuthority('sys:notify:edit')")
    @Operation(operationId = "notify_event_list", summary = "查询可配置的通知事件和变量目录")
    public List<ModuleNotifyEventDef> events() {
        return notifyAdminApi.events();
    }

    @GetMapping("/rules")
    @PreAuthorize("hasAuthority('sys:notify:edit')")
    @Operation(operationId = "notify_rule_list", summary = "查询通知规则")
    public List<NotifyRuleView> rules() {
        return notifyAdminApi.rules();
    }

    @PostMapping("/rules")
    @PreAuthorize("hasAuthority('sys:notify:edit')")
    @Operation(operationId = "notify_rule_create", summary = "创建通知规则")
    public ResponseEntity<UUID> createRule(@RequestBody NotifyRuleCommand command) {
        if (command == null || command.id() != null) {
            throw new BizException(CommonErrors.BAD_REQUEST);
        }
        return ResponseEntity.status(HttpStatus.CREATED).body(notifyAdminApi.saveRule(command));
    }

    @PutMapping("/rules/{id}")
    @PreAuthorize("hasAuthority('sys:notify:edit')")
    @Operation(operationId = "notify_rule_update", summary = "更新通知规则")
    public ResponseEntity<Void> updateRule(
            @PathVariable UUID id, @RequestBody NotifyRuleCommand command) {
        if (command == null || command.id() != null && !id.equals(command.id())) {
            throw new BizException(CommonErrors.BAD_REQUEST);
        }
        notifyAdminApi.saveRule(withId(command, id));
        return ResponseEntity.noContent().build();
    }

    @GetMapping("/templates")
    @PreAuthorize("hasAuthority('sys:notify:edit')")
    @Operation(operationId = "notify_template_list", summary = "查询通知模板")
    public List<NotifyTemplateView> templates() {
        return notifyAdminApi.templates();
    }

    @PostMapping("/templates")
    @PreAuthorize("hasAuthority('sys:notify:edit')")
    @Operation(operationId = "notify_template_create", summary = "创建通知模板")
    public ResponseEntity<NotifyTemplateView> createTemplate(
            @RequestBody NotifyTemplateCommand command) {
        return ResponseEntity.status(HttpStatus.CREATED).body(notifyAdminApi.saveTemplate(command));
    }

    @PutMapping("/templates/{code}")
    @PreAuthorize("hasAuthority('sys:notify:edit')")
    @Operation(operationId = "notify_template_update", summary = "更新通知模板")
    public NotifyTemplateView updateTemplate(
            @PathVariable String code, @RequestBody NotifyTemplateCommand command) {
        if (command == null || !code.equals(command.code())) {
            throw new BizException(CommonErrors.BAD_REQUEST);
        }
        return notifyAdminApi.saveTemplate(command);
    }

    @PostMapping("/rules/{id}/actions/test")
    @PreAuthorize("hasAuthority('sys:notify:edit')")
    @Operation(operationId = "notify_rule_test", summary = "用事件示例变量向当前管理员试发站内通知")
    public ResponseEntity<Void> testRule(
            @PathVariable UUID id, @RequestBody Map<String, Object> variables) {
        notifyAdminApi.testRule(id, variables);
        return ResponseEntity.accepted().build();
    }

    @GetMapping("/stats")
    @PreAuthorize("hasAuthority('sys:notify:view')")
    @Operation(operationId = "notify_stats_get", summary = "查询通知送达与响应统计")
    public NotifyStats stats() {
        return notifyAdminApi.stats();
    }

    private static NotifyRuleCommand withId(NotifyRuleCommand command, UUID id) {
        return new NotifyRuleCommand(
                id,
                command.name(),
                command.eventCode(),
                command.condition(),
                command.recipients(),
                command.channels(),
                command.advanceDays(),
                command.frequency(),
                command.repeatMinutes(),
                command.escalation(),
                command.ackRequired(),
                command.respectQuiet(),
                command.templateCode(),
                command.mergeKeyExpr(),
                command.enabled());
    }
}
