package com.plant.eam.sync.web;

import com.plant.eam.sync.app.SyncReviewService;
import com.plant.eam.sync.app.SyncReviewService.*;
import java.util.*;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.*;

@RestController
@RequestMapping("/api/v1/sync/reviews")
public class SyncReviewController {
    private final SyncReviewService service;

    public SyncReviewController(SyncReviewService service) {
        this.service = service;
    }

    @GetMapping
    @PreAuthorize("hasAnyAuthority('sync:review:propose','sync:review:confirm')")
    public List<SyncReviewView> listSyncReviews(@RequestParam(required = false) UUID opId) {
        return service.list(opId);
    }

    @PostMapping("/{id}/actions/propose")
    @PreAuthorize("hasAuthority('sync:review:propose')")
    public void proposeSyncReview(@PathVariable UUID id, @RequestBody SyncReviewInput input) {
        service.act(id, input, false);
    }

    @PostMapping("/{id}/actions/confirm")
    @PreAuthorize("hasAuthority('sync:review:confirm')")
    public void confirmSyncReview(@PathVariable UUID id, @RequestBody SyncReviewInput input) {
        service.act(id, input, true);
    }
}
