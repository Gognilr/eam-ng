package com.plant.eam.print.web;

import com.plant.eam.print.api.PrintModelView;
import com.plant.eam.print.app.PrintService;
import io.swagger.v3.oas.annotations.Operation;
import java.util.UUID;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.*;

@RestController
@RequestMapping("/mapi/v1/print")
@PreAuthorize("isAuthenticated()")
class MobilePrintController {
    private final PrintService print;

    MobilePrintController(PrintService print) {
        this.print = print;
    }

    @GetMapping("/model")
    @Operation(operationId = "mobile_print_model", summary = "读取共用发布模板和脱敏打印模型；多个模板须明确选择")
    PrintModelView model(
            @RequestParam String docType,
            @RequestParam UUID docId,
            @RequestParam(required = false) String template) {
        return print.mobileModel(docType, docId, template);
    }
}
