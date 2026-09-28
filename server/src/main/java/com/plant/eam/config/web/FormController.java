package com.plant.eam.config.web;

import com.plant.eam.config.api.EffectiveForm;
import com.plant.eam.config.api.FormDef;
import com.plant.eam.config.api.FormFieldConfig;
import com.plant.eam.config.app.FormRuleService;
import io.swagger.v3.oas.annotations.Operation;
import java.util.List;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/v1/config/forms")
public class FormController {

    private final FormRuleService formRuleService;

    public FormController(FormRuleService formRuleService) {
        this.formRuleService = formRuleService;
    }

    @GetMapping
    @PreAuthorize("hasAuthority('sys:form:edit')")
    @Operation(operationId = "config_form_list", summary = "读取可配置表单声明")
    public List<FormDef> forms() {
        return formRuleService.forms();
    }

    @GetMapping("/{code}/fields")
    @PreAuthorize("hasAuthority('sys:form:edit')")
    @Operation(operationId = "config_formField_list", summary = "读取表单字段配置")
    public List<FormFieldConfig> fields(@PathVariable String code) {
        return formRuleService.fields(code);
    }

    @PutMapping("/{code}/fields")
    @PreAuthorize("hasAuthority('sys:form:edit')")
    @Operation(operationId = "config_formField_update", summary = "修改表单字段配置")
    public List<FormFieldConfig> updateFields(
            @PathVariable String code, @RequestBody FormFieldConfigRequest request) {
        return formRuleService.updateFields(code, request.fields());
    }

    @GetMapping("/{code}/effective")
    @Operation(operationId = "config_form_effective", summary = "读取指定端当前生效的表单配置")
    public EffectiveForm effective(
            @PathVariable String code, @RequestParam("channel") String channel) {
        return formRuleService.effective(code, channel);
    }

    public record FormFieldConfigRequest(List<FormFieldConfig> fields) {}
}
