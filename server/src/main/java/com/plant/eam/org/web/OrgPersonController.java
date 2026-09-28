package com.plant.eam.org.web;

import com.plant.eam.common.PageQuery;
import com.plant.eam.common.PageResult;
import com.plant.eam.org.app.OrgPersonCommandService;
import com.plant.eam.org.app.OrgPersonService;
import jakarta.validation.Valid;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;
import java.time.LocalDate;
import java.util.List;
import java.util.UUID;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/v1/org/persons")
public class OrgPersonController {

    private final OrgPersonCommandService commandService;
    private final OrgPersonService personService;

    public OrgPersonController(
            OrgPersonCommandService commandService, OrgPersonService personService) {
        this.commandService = commandService;
        this.personService = personService;
    }

    @GetMapping
    @PreAuthorize("hasAuthority('sys:person:view')")
    public PageResult<OrgPersonService.PersonView> list(
            @RequestParam(defaultValue = "1") int page,
            @RequestParam(defaultValue = "20") int size,
            @RequestParam(required = false) UUID orgUnitId,
            @RequestParam(defaultValue = "ACTIVE") String status,
            @RequestParam(required = false) String search) {
        return personService.persons(new PageQuery(page, size), orgUnitId, status, search, null);
    }

    @GetMapping("/options")
    public List<OrgPersonService.PersonOption> options(
            @RequestParam(required = false) UUID orgUnitId,
            @RequestParam(required = false) String dutyCode,
            @RequestParam(required = false) String qualificationTypeCode,
            @RequestParam(required = false) UUID locationId,
            @RequestParam(required = false) String specialtyCode,
            @RequestParam(required = false) LocalDate onDate) {
        return personService.options(
                new OrgPersonService.PersonOptionFilter(
                        orgUnitId,
                        dutyCode,
                        qualificationTypeCode,
                        locationId,
                        specialtyCode,
                        onDate),
                null);
    }

    @GetMapping("/{id}")
    @PreAuthorize("hasAuthority('sys:person:view')")
    public OrgPersonService.PersonView get(@PathVariable UUID id) {
        return personService.person(id, null);
    }

    @PostMapping
    @PreAuthorize("hasAuthority('sys:person:edit')")
    public ResponseEntity<OrgPersonService.PersonView> create(
            @Valid @RequestBody PersonRequest request) {
        OrgPersonService.PersonView created =
                personService.createPerson(
                        new OrgPersonService.PersonCommand(
                                request.empNo(),
                                request.name(),
                                request.personType(),
                                request.orgUnitId(),
                                request.specialtyCodes(),
                                request.mobile(),
                                request.photoFileId(),
                                request.signatureSampleFileId(),
                                request.remark()),
                        null);
        return ResponseEntity.status(201).body(created);
    }

    @PutMapping("/{id}")
    @PreAuthorize("hasAuthority('sys:person:edit')")
    public OrgPersonService.PersonView update(
            @PathVariable UUID id, @Valid @RequestBody PersonUpdateRequest request) {
        return personService.updatePerson(
                id,
                new OrgPersonService.PersonUpdateCommand(
                        request.version(),
                        request.empNo(),
                        request.name(),
                        request.personType(),
                        request.orgUnitId(),
                        request.specialtyCodes(),
                        request.mobile(),
                        request.photoFileId(),
                        request.signatureSampleFileId(),
                        request.remark()),
                null);
    }

    @PostMapping("/{id}/actions/leave")
    @PreAuthorize("hasAuthority('sys:person:edit')")
    public ResponseEntity<Void> leave(
            @PathVariable UUID id, @Valid @RequestBody LeaveRequest request) {
        commandService.leave(
                id,
                new OrgPersonCommandService.LeaveCommand(
                        request.version(), request.leftDate(), request.reason()),
                null);
        return ResponseEntity.noContent().build();
    }

    public record LeaveRequest(
            @Min(0) long version, @NotNull LocalDate leftDate, @Size(max = 200) String reason) {}

    public record PersonRequest(
            @NotBlank @Size(max = 32) String empNo,
            @NotBlank @Size(max = 50) String name,
            @NotBlank @Size(max = 16) String personType,
            @NotNull UUID orgUnitId,
            List<@NotBlank @Size(max = 32) String> specialtyCodes,
            @Size(max = 50) String mobile,
            UUID photoFileId,
            UUID signatureSampleFileId,
            @Size(max = 200) String remark) {}

    public record PersonUpdateRequest(
            @Min(0) long version,
            @NotBlank @Size(max = 32) String empNo,
            @NotBlank @Size(max = 50) String name,
            @NotBlank @Size(max = 16) String personType,
            @NotNull UUID orgUnitId,
            List<@NotBlank @Size(max = 32) String> specialtyCodes,
            @Size(max = 50) String mobile,
            UUID photoFileId,
            UUID signatureSampleFileId,
            @Size(max = 200) String remark) {}
}
