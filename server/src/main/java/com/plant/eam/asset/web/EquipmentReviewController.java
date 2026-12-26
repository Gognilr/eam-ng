package com.plant.eam.asset.web;

import com.plant.eam.asset.api.*;
import com.plant.eam.asset.app.*;
import jakarta.validation.Valid;
import java.util.*;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.*;

@RestController
@RequestMapping("/api/v1/asset/equipment-reviews")
public class EquipmentReviewController {
    private final EquipmentCreationService creation;
    private final EquipmentUpdateService updates;
    private final EquipmentMasterReviews reviews;

    public EquipmentReviewController(
            EquipmentCreationService creation,
            EquipmentUpdateService updates,
            EquipmentMasterReviews reviews) {
        this.creation = creation;
        this.updates = updates;
        this.reviews = reviews;
    }

    @GetMapping
    @PreAuthorize("hasAnyAuthority('asset:equipment:edit','asset:equipment:confirm')")
    public List<EquipmentMasterReviews.EquipmentReviewView> equipmentReviews() {
        return reviews.visible();
    }

    @PostMapping("/actions/submit-create")
    @PreAuthorize("hasAuthority('asset:equipment:edit')")
    public UUID submitEquipmentCreation(@Valid @RequestBody EquipmentCreateRequest request) {
        return creation.submitCreate(request);
    }

    @PostMapping("/{id}/actions/submit-update")
    @PreAuthorize("hasAuthority('asset:equipment:edit')")
    public UUID submitEquipmentUpdate(
            @PathVariable UUID id, @Valid @RequestBody EquipmentUpdateRequest request) {
        return updates.submitUpdate(id, request);
    }
}
