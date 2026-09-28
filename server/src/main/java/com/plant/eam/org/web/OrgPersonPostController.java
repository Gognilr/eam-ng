package com.plant.eam.org.web;

import com.plant.eam.org.app.OrgPersonPostService;
import jakarta.validation.Valid;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotNull;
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
@RequestMapping("/api/v1/org/person-posts")
public class OrgPersonPostController {

    private final OrgPersonPostService service;

    public OrgPersonPostController(OrgPersonPostService service) {
        this.service = service;
    }

    @GetMapping
    @PreAuthorize("hasAuthority('sys:person:view')")
    public List<OrgPersonPostService.PersonPostView> list(
            @RequestParam(required = false) UUID personId) {
        return service.list(personId, null);
    }

    @PostMapping
    @PreAuthorize("hasAuthority('sys:person:edit')")
    public ResponseEntity<OrgPersonPostService.PersonPostView> create(
            @Valid @RequestBody PersonPostRequest request) {
        OrgPersonPostService.PersonPostView created = service.create(command(request), null);
        return ResponseEntity.status(HttpStatus.CREATED).body(created);
    }

    @PutMapping("/{id}")
    @PreAuthorize("hasAuthority('sys:person:edit')")
    public OrgPersonPostService.PersonPostView update(
            @PathVariable UUID id, @Valid @RequestBody PersonPostUpdateRequest request) {
        return service.update(id, request.version(), command(request), null);
    }

    private OrgPersonPostService.PersonPostCommand command(PersonPostFields request) {
        return new OrgPersonPostService.PersonPostCommand(
                request.personId(),
                request.postId(),
                request.primaryPost(),
                request.startDate(),
                request.endDate());
    }

    private interface PersonPostFields {
        UUID personId();

        UUID postId();

        boolean primaryPost();

        LocalDate startDate();

        LocalDate endDate();
    }

    public record PersonPostRequest(
            @NotNull UUID personId,
            @NotNull UUID postId,
            boolean primaryPost,
            @NotNull LocalDate startDate,
            LocalDate endDate)
            implements PersonPostFields {}

    public record PersonPostUpdateRequest(
            @Min(0) long version,
            @NotNull UUID personId,
            @NotNull UUID postId,
            boolean primaryPost,
            @NotNull LocalDate startDate,
            LocalDate endDate)
            implements PersonPostFields {}
}
