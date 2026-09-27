package com.plant.eam.demo.web;

import com.plant.eam.demo.api.DemoRequestPage;
import com.plant.eam.demo.api.DemoRequestView;
import com.plant.eam.demo.app.DemoRequestService;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;
import java.net.URI;
import java.util.UUID;
import org.springframework.context.annotation.Profile;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

@RestController
@Profile({"dev", "test"})
@RequestMapping("/api/v1/demo/requests")
public class DemoRequestController {

    private final DemoRequestService demoRequestService;

    public DemoRequestController(DemoRequestService demoRequestService) {
        this.demoRequestService = demoRequestService;
    }

    @GetMapping
    @PreAuthorize("hasAuthority('demo:request:view')")
    public DemoRequestPage list(
            @RequestParam(defaultValue = "1") int page,
            @RequestParam(defaultValue = "20") int size) {
        return demoRequestService.list(page, size, null);
    }

    @PostMapping
    @PreAuthorize("hasAuthority('demo:request:create')")
    public ResponseEntity<DemoRequestView> create(@Valid @RequestBody CreateRequest request) {
        DemoRequestView created =
                demoRequestService.create(
                        new DemoRequestService.CreateCommand(
                                request.title(), request.description(), request.approverUserId()));
        return ResponseEntity.created(URI.create("/api/v1/demo/requests/" + created.id()))
                .body(created);
    }

    @GetMapping("/{id}")
    @PreAuthorize("hasAuthority('demo:request:view')")
    public DemoRequestView get(@PathVariable UUID id) {
        return demoRequestService.get(id);
    }

    @PostMapping("/{id}/actions/submit")
    @PreAuthorize("hasAuthority('demo:request:submit')")
    public DemoRequestView submit(
            @PathVariable UUID id, @Valid @RequestBody SubmitRequest request) {
        return demoRequestService.submit(id, request.version());
    }

    @PostMapping("/{id}/actions/attachments")
    @PreAuthorize("hasAuthority('demo:request:create')")
    public ResponseEntity<Void> attach(
            @PathVariable UUID id, @Valid @RequestBody AttachmentRequest request) {
        demoRequestService.attach(id, request.fileId(), request.category());
        return ResponseEntity.noContent().build();
    }

    public record CreateRequest(
            @NotBlank @Size(max = 200) String title,
            @Size(max = 4000) String description,
            @NotNull UUID approverUserId) {}

    public record SubmitRequest(@NotNull Long version) {}

    public record AttachmentRequest(@NotNull UUID fileId, @NotBlank String category) {}
}
