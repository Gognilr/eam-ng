package com.plant.eam.inspection.web;

import static com.plant.eam.inspection.api.AnomalyModel.*;

import com.plant.eam.common.PageResult;
import com.plant.eam.inspection.app.AnomalyFieldService;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import java.util.UUID;
import org.springframework.http.CacheControl;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.*;

@RestController
@Tag(name = "inspection")
public class AnomalyMobileController {
    private final AnomalyFieldService service;

    public AnomalyMobileController(AnomalyFieldService service) {
        this.service = service;
    }

    @GetMapping("/api/v1/inspection/anomalies/target")
    @PreAuthorize("hasAuthority('inspection:anomaly:report')")
    @Operation(operationId = "inspection_anomaly_target", summary = "按设备编码或位置位号查可上报对象及现象")
    public AnomalyTarget target(
            @RequestParam String code, @RequestParam(defaultValue = "false") boolean location) {
        return service.target(code, location, false);
    }

    @GetMapping("/mapi/v1/inspection/anomalies/target")
    @PreAuthorize("hasAuthority('inspection:anomaly:report')")
    @Operation(operationId = "inspection_field_anomaly_target", summary = "受控终端按设备编码或位置位号查上报对象")
    public AnomalyTarget fieldTarget(
            @RequestParam String code, @RequestParam(defaultValue = "false") boolean location) {
        return service.target(code, location, true);
    }

    @GetMapping("/mapi/v1/inspection/anomalies")
    @PreAuthorize("hasAuthority('inspection:anomaly:view')")
    @Operation(operationId = "inspection_field_anomalies", summary = "受控终端查询可见异常和复查期限")
    public PageResult<AnomalySummary> list(
            @RequestParam(required = false) UUID equipmentId,
            @RequestParam(required = false) String status,
            @RequestParam(defaultValue = "1") int page,
            @RequestParam(defaultValue = "20") int size) {
        return service.list(equipmentId, status, page, size);
    }

    @GetMapping("/mapi/v1/inspection/anomalies/{id}")
    @PreAuthorize("hasAuthority('inspection:anomaly:view')")
    @Operation(operationId = "inspection_field_anomaly", summary = "受控终端读取各次发现、分支和现场动作")
    public AnomalyDetail detail(@PathVariable UUID id) {
        return service.detail(id);
    }

    @GetMapping("/mapi/v1/inspection/anomalies/{id}/photos/{fileId}")
    @PreAuthorize("hasAuthority('inspection:anomaly:view')")
    @Operation(operationId = "inspection_field_anomaly_photo", summary = "读取本人当前可见异常原件中的照片缩略图")
    public ResponseEntity<AnomalyThumbnail> photo(
            @PathVariable UUID id, @PathVariable UUID fileId) {
        return ResponseEntity.ok()
                .cacheControl(CacheControl.noStore())
                .body(service.photo(id, fileId));
    }
}
