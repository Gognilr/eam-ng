package com.plant.eam.audit.web;

import com.plant.eam.audit.api.AuditDigestView;
import com.plant.eam.audit.api.AuditLogFilter;
import com.plant.eam.audit.api.AuditLogView;
import com.plant.eam.audit.api.AuditRangeResult;
import com.plant.eam.audit.app.AuditHashService;
import com.plant.eam.audit.app.AuditQueryService;
import com.plant.eam.common.PageQuery;
import com.plant.eam.common.PageResult;
import io.swagger.v3.oas.annotations.Operation;
import java.time.LocalDate;
import java.time.OffsetDateTime;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.*;

@RestController
@RequestMapping("/api/v1/audit")
@PreAuthorize("hasAuthority('sys:audit:view')")
public class AuditController {
    private final AuditQueryService queries;
    private final AuditHashService hashes;

    public AuditController(AuditQueryService queries, AuditHashService hashes) {
        this.queries = queries;
        this.hashes = hashes;
    }

    @GetMapping("/logs")
    @Operation(operationId = "audit_log_list", summary = "分页查询审计日志")
    public PageResult<AuditLogView> logs(
            @ModelAttribute AuditLogFilter filter,
            @RequestParam(defaultValue = "1") int page,
            @RequestParam(defaultValue = "20") int size) {
        return queries.logs(filter, new PageQuery(page, size));
    }

    @GetMapping("/digests")
    @Operation(operationId = "audit_digest_list", summary = "分页查询审计日摘要")
    public PageResult<AuditDigestView> digests(
            @RequestParam(required = false) LocalDate from,
            @RequestParam(required = false) LocalDate to,
            @RequestParam(defaultValue = "1") int page,
            @RequestParam(defaultValue = "20") int size) {
        return queries.digests(from, to, new PageQuery(page, size));
    }

    @PostMapping("/logs/actions/verify-chain")
    @Operation(operationId = "audit_chain_verify", summary = "校验审计哈希链及日摘要")
    public AuditRangeResult verify(@RequestBody(required = false) VerifyRequest request) {
        return hashes.verifyRange(
                request == null ? null : request.from(), request == null ? null : request.to());
    }

    public record VerifyRequest(OffsetDateTime from, OffsetDateTime to) {}
}
