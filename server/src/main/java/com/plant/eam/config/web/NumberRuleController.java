package com.plant.eam.config.web;

import com.plant.eam.config.api.NumberRuleView;
import com.plant.eam.config.app.NumberRuleService;
import io.swagger.v3.oas.annotations.Operation;
import java.util.List;
import java.util.Map;
import org.springframework.http.HttpStatus;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/v1/config/number-rules")
@PreAuthorize("hasAuthority('sys:config:edit')")
public class NumberRuleController {

    private final NumberRuleService numberRuleService;

    public NumberRuleController(NumberRuleService numberRuleService) {
        this.numberRuleService = numberRuleService;
    }

    @GetMapping
    @Operation(operationId = "config_numberRule_list", summary = "读取编码规则")
    public List<NumberRuleView> list() {
        return numberRuleService.rules();
    }

    @PostMapping
    @ResponseStatus(HttpStatus.CREATED)
    @Operation(operationId = "config_numberRule_create", summary = "新增编码规则")
    public NumberRuleView create(@RequestBody NumberRuleRequest request) {
        return numberRuleService.create(request.code(), request.name(), request.segments());
    }

    @PutMapping("/{code}")
    @Operation(operationId = "config_numberRule_update", summary = "修改编码规则")
    public NumberRuleView update(
            @PathVariable String code, @RequestBody NumberRuleRequest request) {
        return numberRuleService.update(
                code, request.name(), request.segments(), request.enabled(), request.version());
    }

    @PostMapping("/{code}/actions/preview")
    @Operation(operationId = "config_numberRule_preview", summary = "预览下一个编号")
    public String preview(
            @PathVariable String code,
            @RequestBody(required = false) NumberPreviewRequest request) {
        return numberRuleService.preview(code, request == null ? Map.of() : request.context());
    }

    public record NumberRuleRequest(
            String code,
            String name,
            List<Map<String, Object>> segments,
            boolean enabled,
            Long version) {}

    public record NumberPreviewRequest(Map<String, Object> context) {}
}
