package com.plant.eam.org.web;

import com.plant.eam.org.app.OrgChangeLogView;
import com.plant.eam.org.app.OrgUnitCommandService;
import com.plant.eam.org.app.OrgUnitView;
import jakarta.validation.Valid;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;
import java.util.List;
import java.util.Set;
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
public class OrgUnitController {

    private final OrgUnitCommandService commandService;

    public OrgUnitController(OrgUnitCommandService commandService) {
        this.commandService = commandService;
    }

    @GetMapping("/units")
    @PreAuthorize("hasAuthority('sys:org:view')")
    public List<OrgUnitView> listUnits(
            @RequestParam(defaultValue = "false") boolean includeDisabled) {
        return commandService.list(includeDisabled);
    }

    @PostMapping("/units")
    @PreAuthorize("hasAuthority('sys:org:edit')")
    public ResponseEntity<OrgUnitView> createUnit(@Valid @RequestBody CreateUnitRequest request) {
        OrgUnitView created =
                commandService.create(
                        new OrgUnitCommandService.CreateUnitCommand(
                                request.name(),
                                request.parentId(),
                                request.shortName(),
                                request.typeCode(),
                                request.supervisorPostId(),
                                request.sort(),
                                request.remark(),
                                request.reason()));
        return ResponseEntity.status(HttpStatus.CREATED).body(created);
    }

    @GetMapping("/units/{id}")
    @PreAuthorize("hasAuthority('sys:org:view')")
    public OrgUnitView getUnit(@PathVariable UUID id) {
        return commandService.get(id);
    }

    @PutMapping("/units/{id}")
    @PreAuthorize("hasAuthority('sys:org:edit')")
    public OrgUnitView updateUnit(
            @PathVariable UUID id, @Valid @RequestBody UpdateUnitRequest request) {
        return commandService.update(
                id,
                new OrgUnitCommandService.UpdateUnitCommand(
                        request.version(),
                        request.name(),
                        request.shortName(),
                        request.typeCode(),
                        request.supervisorPostId(),
                        request.sort(),
                        request.remark(),
                        request.reason()));
    }

    @PostMapping("/units/{id}/actions/move")
    @PreAuthorize("hasAuthority('sys:org:edit')")
    public OrgUnitView moveUnit(
            @PathVariable UUID id, @Valid @RequestBody MoveUnitRequest request) {
        return commandService.move(
                id,
                new OrgUnitCommandService.MoveUnitCommand(
                        request.version(), request.parentId(), request.reason()));
    }

    @PostMapping("/units/{id}/actions/set-tags")
    @PreAuthorize("hasAuthority('sys:org:edit')")
    public ResponseEntity<Void> setTags(
            @PathVariable UUID id, @Valid @RequestBody SetTagsRequest request) {
        commandService.setTags(
                id,
                new OrgUnitCommandService.SetUnitTagsCommand(
                        request.version(), request.tagCodes(), request.reason()));
        return ResponseEntity.noContent().build();
    }

    @PostMapping("/units/{id}/actions/disable")
    @PreAuthorize("hasAuthority('sys:org:edit')")
    public OrgUnitView disableUnit(
            @PathVariable UUID id, @Valid @RequestBody StatusRequest request) {
        return commandService.disable(
                id,
                new OrgUnitCommandService.StatusChangeCommand(request.version(), request.reason()));
    }

    @PostMapping("/units/{id}/actions/enable")
    @PreAuthorize("hasAuthority('sys:org:edit')")
    public OrgUnitView enableUnit(
            @PathVariable UUID id, @Valid @RequestBody StatusRequest request) {
        return commandService.enable(
                id,
                new OrgUnitCommandService.StatusChangeCommand(request.version(), request.reason()));
    }

    @GetMapping("/units/{id}/change-logs")
    @PreAuthorize("hasAuthority('sys:org:view')")
    public List<OrgChangeLogView> changeLogs(@PathVariable UUID id) {
        return commandService.changeLogs(id);
    }

    public record CreateUnitRequest(
            @NotBlank @Size(max = 100) String name,
            UUID parentId,
            @Size(max = 50) String shortName,
            @NotBlank @Size(max = 32) String typeCode,
            UUID supervisorPostId,
            @Min(0) Integer sort,
            @Size(max = 200) String remark,
            @Size(max = 200) String reason) {}

    public record UpdateUnitRequest(
            @Min(0) long version,
            @NotBlank @Size(max = 100) String name,
            @Size(max = 50) String shortName,
            @NotBlank @Size(max = 32) String typeCode,
            UUID supervisorPostId,
            @Min(0) Integer sort,
            @Size(max = 200) String remark,
            @Size(max = 200) String reason) {}

    public record MoveUnitRequest(
            @Min(0) long version, UUID parentId, @Size(max = 200) String reason) {}

    public record SetTagsRequest(
            @Min(0) long version,
            Set<@NotBlank @Size(max = 32) String> tagCodes,
            @Size(max = 200) String reason) {}

    public record StatusRequest(@Min(0) long version, @Size(max = 200) String reason) {}
}
