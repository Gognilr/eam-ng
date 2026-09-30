package com.plant.eam.audit.web;

import com.plant.eam.audit.api.*;
import com.plant.eam.audit.app.*;
import io.swagger.v3.oas.annotations.Operation;
import java.util.*;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.*;

@RestController
@RequestMapping("/api/v1/audit")
@PreAuthorize("isAuthenticated()")
public class SignatureController {
    private final SignatureService signatures;
    private final ChangeHistoryService changes;

    public SignatureController(SignatureService signatures, ChangeHistoryService changes) {
        this.signatures = signatures;
        this.changes = changes;
    }

    @GetMapping("/signatures")
    @Operation(operationId = "audit_signature_list", summary = "查询单据签名及实时有效性")
    public List<SignatureStatus> signatures(
            @RequestParam String docType, @RequestParam UUID docId) {
        return signatures.forDocument(docType, docId);
    }

    @GetMapping("/changes")
    @Operation(operationId = "audit_change_list", summary = "按对象权限查询字段变更历史")
    public List<ChangeHistoryView> changes(
            @RequestParam String entityType, @RequestParam UUID entityId) {
        return changes.history(entityType, entityId);
    }

    @GetMapping("/signature-samples/me")
    @Operation(operationId = "audit_signature_sample_current", summary = "查询本人签名样引用")
    public SampleView sample() {
        return new SampleView(signatures.ownSample());
    }

    @PutMapping("/signature-samples/me")
    @Operation(operationId = "audit_signature_sample_replace", summary = "口令再认证后重签本人签名样")
    public void replace(@RequestBody SampleRequest request) {
        signatures.replaceOwnSample(request.imageFileId(), request.password());
    }

    public record SampleView(UUID imageFileId) {}

    public record SampleRequest(UUID imageFileId, String password) {
        @Override
        public String toString() {
            return "SampleRequest[口令已隐藏]";
        }
    }
}
