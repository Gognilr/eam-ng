package com.plant.eam.org.web;

import com.plant.eam.org.app.OrgCatalogService;
import jakarta.validation.Valid;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;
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
public class OrgCatalogController {

    private final OrgCatalogService service;

    public OrgCatalogController(OrgCatalogService service) {
        this.service = service;
    }

    @GetMapping("/types")
    @PreAuthorize("hasAuthority('sys:org:view')")
    public List<OrgCatalogService.OrgTypeView> types(
            @RequestParam(defaultValue = "false") boolean includeDisabled) {
        return service.types(includeDisabled);
    }

    @PostMapping("/types")
    @PreAuthorize("hasAuthority('sys:org:edit')")
    public ResponseEntity<OrgCatalogService.OrgTypeView> createType(
            @Valid @RequestBody TypeRequest request) {
        return ResponseEntity.status(HttpStatus.CREATED)
                .body(
                        service.createType(
                                new OrgCatalogService.TypeCommand(
                                        request.code(),
                                        request.name(),
                                        request.description(),
                                        request.sort(),
                                        request.enabled())));
    }

    @PutMapping("/types/{id}")
    @PreAuthorize("hasAuthority('sys:org:edit')")
    public OrgCatalogService.OrgTypeView updateType(
            @PathVariable UUID id, @Valid @RequestBody TypeUpdateRequest request) {
        return service.updateType(
                id,
                request.version(),
                new OrgCatalogService.TypeCommand(
                        request.code(),
                        request.name(),
                        request.description(),
                        request.sort(),
                        request.enabled()));
    }

    @GetMapping("/tags")
    @PreAuthorize("hasAuthority('sys:org:view')")
    public List<OrgCatalogService.OrgTagView> tags(
            @RequestParam(defaultValue = "false") boolean includeDisabled) {
        return service.tags(includeDisabled);
    }

    @PostMapping("/tags")
    @PreAuthorize("hasAuthority('sys:org:edit')")
    public ResponseEntity<OrgCatalogService.OrgTagView> createTag(
            @Valid @RequestBody TagRequest request) {
        return ResponseEntity.status(HttpStatus.CREATED)
                .body(
                        service.createTag(
                                new OrgCatalogService.TagCommand(
                                        request.code(),
                                        request.name(),
                                        request.description(),
                                        request.uniqueOrganization(),
                                        request.enabled())));
    }

    @PutMapping("/tags/{id}")
    @PreAuthorize("hasAuthority('sys:org:edit')")
    public OrgCatalogService.OrgTagView updateTag(
            @PathVariable UUID id, @Valid @RequestBody TagUpdateRequest request) {
        return service.updateTag(
                id,
                request.version(),
                new OrgCatalogService.TagCommand(
                        request.code(),
                        request.name(),
                        request.description(),
                        request.uniqueOrganization(),
                        request.enabled()));
    }

    @GetMapping("/duties")
    @PreAuthorize("hasAuthority('sys:org:view')")
    public List<OrgCatalogService.OrgDutyView> duties(
            @RequestParam(defaultValue = "false") boolean includeDisabled) {
        return service.duties(includeDisabled);
    }

    @PostMapping("/duties")
    @PreAuthorize("hasAuthority('sys:org:edit')")
    public ResponseEntity<OrgCatalogService.OrgDutyView> createDuty(
            @Valid @RequestBody DutyRequest request) {
        return ResponseEntity.status(HttpStatus.CREATED)
                .body(
                        service.createDuty(
                                new OrgCatalogService.DutyCommand(
                                        request.code(),
                                        request.name(),
                                        request.rank(),
                                        request.description(),
                                        request.enabled())));
    }

    @PutMapping("/duties/{id}")
    @PreAuthorize("hasAuthority('sys:org:edit')")
    public OrgCatalogService.OrgDutyView updateDuty(
            @PathVariable UUID id, @Valid @RequestBody DutyUpdateRequest request) {
        return service.updateDuty(
                id,
                request.version(),
                new OrgCatalogService.DutyCommand(
                        request.code(),
                        request.name(),
                        request.rank(),
                        request.description(),
                        request.enabled()));
    }

    @GetMapping("/posts")
    @PreAuthorize("hasAuthority('sys:org:view')")
    public List<OrgCatalogService.OrgPostView> posts(
            @RequestParam(required = false) UUID orgUnitId,
            @RequestParam(defaultValue = "false") boolean includeDisabled) {
        return service.posts(orgUnitId, includeDisabled);
    }

    @PostMapping("/posts")
    @PreAuthorize("hasAuthority('sys:org:edit')")
    public ResponseEntity<OrgCatalogService.OrgPostView> createPost(
            @Valid @RequestBody PostRequest request) {
        return ResponseEntity.status(HttpStatus.CREATED)
                .body(service.createPost(postCommand(request)));
    }

    @PutMapping("/posts/{id}")
    @PreAuthorize("hasAuthority('sys:org:edit')")
    public OrgCatalogService.OrgPostView updatePost(
            @PathVariable UUID id, @Valid @RequestBody PostUpdateRequest request) {
        return service.updatePost(id, request.version(), postCommand(request));
    }

    private OrgCatalogService.PostCommand postCommand(PostFields request) {
        return new OrgCatalogService.PostCommand(
                request.code(),
                request.name(),
                request.orgUnitId(),
                request.dutyCode(),
                request.description(),
                request.sort(),
                request.enabled());
    }

    private interface PostFields {
        String code();

        String name();

        UUID orgUnitId();

        String dutyCode();

        String description();

        Integer sort();

        Boolean enabled();
    }

    public record TypeRequest(
            @NotBlank @Pattern(regexp = "^[A-Z][A-Z0-9_]*$") @Size(max = 32) String code,
            @NotBlank @Size(max = 50) String name,
            @Size(max = 200) String description,
            @Min(0) Integer sort,
            Boolean enabled) {}

    public record TypeUpdateRequest(
            @Min(0) long version,
            @NotBlank @Pattern(regexp = "^[A-Z][A-Z0-9_]*$") @Size(max = 32) String code,
            @NotBlank @Size(max = 50) String name,
            @Size(max = 200) String description,
            @Min(0) Integer sort,
            Boolean enabled) {}

    public record TagRequest(
            @NotBlank @Pattern(regexp = "^[A-Z][A-Z0-9_]*$") @Size(max = 32) String code,
            @NotBlank @Size(max = 50) String name,
            @Size(max = 200) String description,
            Boolean uniqueOrganization,
            Boolean enabled) {}

    public record TagUpdateRequest(
            @Min(0) long version,
            @NotBlank @Pattern(regexp = "^[A-Z][A-Z0-9_]*$") @Size(max = 32) String code,
            @NotBlank @Size(max = 50) String name,
            @Size(max = 200) String description,
            Boolean uniqueOrganization,
            Boolean enabled) {}

    public record DutyRequest(
            @NotBlank @Pattern(regexp = "^[A-Z][A-Z0-9_]*$") @Size(max = 32) String code,
            @NotBlank @Size(max = 50) String name,
            @Min(0) int rank,
            @Size(max = 200) String description,
            Boolean enabled) {}

    public record DutyUpdateRequest(
            @Min(0) long version,
            @NotBlank @Pattern(regexp = "^[A-Z][A-Z0-9_]*$") @Size(max = 32) String code,
            @NotBlank @Size(max = 50) String name,
            @Min(0) int rank,
            @Size(max = 200) String description,
            Boolean enabled) {}

    public record PostRequest(
            @NotBlank @Pattern(regexp = "^[A-Z][A-Z0-9_]*$") @Size(max = 32) String code,
            @NotBlank @Size(max = 100) String name,
            @NotNull UUID orgUnitId,
            @Pattern(regexp = "^[A-Z][A-Z0-9_]*$") @Size(max = 32) String dutyCode,
            @Size(max = 500) String description,
            @Min(0) Integer sort,
            Boolean enabled)
            implements PostFields {}

    public record PostUpdateRequest(
            @Min(0) long version,
            @NotBlank @Pattern(regexp = "^[A-Z][A-Z0-9_]*$") @Size(max = 32) String code,
            @NotBlank @Size(max = 100) String name,
            @NotNull UUID orgUnitId,
            @Pattern(regexp = "^[A-Z][A-Z0-9_]*$") @Size(max = 32) String dutyCode,
            @Size(max = 500) String description,
            @Min(0) Integer sort,
            Boolean enabled)
            implements PostFields {}
}
