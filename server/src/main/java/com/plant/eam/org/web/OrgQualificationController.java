package com.plant.eam.org.web;

import com.plant.eam.org.app.OrgQualificationService;
import jakarta.validation.Valid;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;
import java.time.LocalDate;
import java.util.List;
import java.util.UUID;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.validation.annotation.Validated;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

@Validated
@RestController
@RequestMapping("/api/v1/org")
public class OrgQualificationController {

    private final OrgQualificationService service;

    public OrgQualificationController(OrgQualificationService service) {
        this.service = service;
    }

    @GetMapping("/qualification-types")
    @PreAuthorize("hasAuthority('sys:qual:edit')")
    public List<OrgQualificationService.QualificationTypeView> types(
            @RequestParam(defaultValue = "false") boolean includeDisabled) {
        return service.types(includeDisabled);
    }

    @PostMapping("/qualification-types")
    @PreAuthorize("hasAuthority('sys:qual:edit')")
    public ResponseEntity<OrgQualificationService.QualificationTypeView> createType(
            @Valid @RequestBody QualificationTypeRequest request) {
        OrgQualificationService.QualificationTypeView created =
                service.createType(typeCommand(request));
        return ResponseEntity.status(HttpStatus.CREATED).body(created);
    }

    @PutMapping("/qualification-types/{id}")
    @PreAuthorize("hasAuthority('sys:qual:edit')")
    public OrgQualificationService.QualificationTypeView updateType(
            @PathVariable UUID id, @Valid @RequestBody QualificationTypeUpdateRequest request) {
        return service.updateType(id, request.version(), typeCommand(request));
    }

    @GetMapping("/qualifications")
    @PreAuthorize("hasAuthority('sys:qual:view')")
    public List<OrgQualificationService.QualificationView> qualifications(
            @RequestParam(required = false) UUID personId,
            @RequestParam(required = false) String typeCode,
            @RequestParam(required = false) String status) {
        return service.qualifications(personId, typeCode, status, null);
    }

    @PostMapping("/qualifications")
    @PreAuthorize("hasAuthority('sys:qual:edit')")
    public ResponseEntity<OrgQualificationService.QualificationView> grant(
            @Valid @RequestBody QualificationRequest request) {
        OrgQualificationService.QualificationView created =
                service.grant(
                        new OrgQualificationService.QualificationCommand(
                                request.personId(),
                                request.typeCode(),
                                request.locationIds(),
                                request.specialtyCodes(),
                                request.certNo(),
                                request.issuer(),
                                request.validFrom(),
                                request.validTo(),
                                request.attachmentFileIds()),
                        null);
        return ResponseEntity.status(HttpStatus.CREATED).body(created);
    }

    @PutMapping("/qualifications/{id}")
    @PreAuthorize("hasAuthority('sys:qual:edit')")
    public OrgQualificationService.QualificationView update(
            @PathVariable UUID id, @Valid @RequestBody QualificationUpdateRequest request) {
        return service.updateQualification(
                id,
                new OrgQualificationService.QualificationUpdateCommand(
                        request.version(),
                        request.personId(),
                        request.typeCode(),
                        request.locationIds(),
                        request.specialtyCodes(),
                        request.certNo(),
                        request.issuer(),
                        request.validFrom(),
                        request.validTo(),
                        request.attachmentFileIds()),
                null);
    }

    @PostMapping("/qualifications/{id}/actions/revoke")
    @PreAuthorize("hasAuthority('sys:qual:edit')")
    public ResponseEntity<Void> revoke(
            @PathVariable UUID id, @Valid @RequestBody RevokeRequest request) {
        service.revoke(id, request.version(), request.reason(), null);
        return ResponseEntity.noContent().build();
    }

    private OrgQualificationService.QualificationTypeCommand typeCommand(
            QualificationTypeFields request) {
        return new OrgQualificationService.QualificationTypeCommand(
                request.code(),
                request.name(),
                request.category(),
                request.scopeKind(),
                request.defaultValidMonths(),
                request.remindDays(),
                request.requiresAttachment(),
                request.description(),
                request.enabled());
    }

    private interface QualificationTypeFields {
        String code();

        String name();

        String category();

        String scopeKind();

        Integer defaultValidMonths();

        int remindDays();

        boolean requiresAttachment();

        String description();

        boolean enabled();
    }

    public record QualificationTypeRequest(
            @NotBlank @Pattern(regexp = "^[A-Z][A-Z0-9_]*$") @Size(max = 32) String code,
            @NotBlank @Size(max = 100) String name,
            @NotBlank @Pattern(regexp = "^(APPROVAL|ROLE|CERT)$") String category,
            @NotBlank @Pattern(regexp = "^(NONE|LOCATION|SPECIALTY)$") String scopeKind,
            @Min(1) Integer defaultValidMonths,
            @Min(0) int remindDays,
            boolean requiresAttachment,
            @Size(max = 500) String description,
            boolean enabled)
            implements QualificationTypeFields {}

    public record QualificationTypeUpdateRequest(
            @Min(0) long version,
            @NotBlank @Pattern(regexp = "^[A-Z][A-Z0-9_]*$") @Size(max = 32) String code,
            @NotBlank @Size(max = 100) String name,
            @NotBlank @Pattern(regexp = "^(APPROVAL|ROLE|CERT)$") String category,
            @NotBlank @Pattern(regexp = "^(NONE|LOCATION|SPECIALTY)$") String scopeKind,
            @Min(1) Integer defaultValidMonths,
            @Min(0) int remindDays,
            boolean requiresAttachment,
            @Size(max = 500) String description,
            boolean enabled)
            implements QualificationTypeFields {}

    public record QualificationRequest(
            @NotNull UUID personId,
            @NotBlank @Pattern(regexp = "^[A-Z][A-Z0-9_]*$") @Size(max = 32) String typeCode,
            List<@NotNull UUID> locationIds,
            List<@NotBlank @Size(max = 32) String> specialtyCodes,
            @Size(max = 100) String certNo,
            @Size(max = 100) String issuer,
            @NotNull LocalDate validFrom,
            LocalDate validTo,
            List<@NotNull UUID> attachmentFileIds) {}

    public record QualificationUpdateRequest(
            @Min(0) long version,
            @NotNull UUID personId,
            @NotBlank @Pattern(regexp = "^[A-Z][A-Z0-9_]*$") @Size(max = 32) String typeCode,
            List<@NotNull UUID> locationIds,
            List<@NotBlank @Size(max = 32) String> specialtyCodes,
            @Size(max = 100) String certNo,
            @Size(max = 100) String issuer,
            @NotNull LocalDate validFrom,
            LocalDate validTo,
            List<@NotNull UUID> attachmentFileIds) {}

    public record RevokeRequest(@Min(0) long version, @Size(max = 200) String reason) {}
}
