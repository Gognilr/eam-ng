package com.plant.eam.iam.web;

import com.plant.eam.iam.app.UnlockIamAccountService;
import jakarta.validation.Valid;
import jakarta.validation.constraints.Min;
import java.util.UUID;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/v1/iam/users")
public class IamUserAdministrationController {

    private final UnlockIamAccountService unlockIamAccountService;

    public IamUserAdministrationController(UnlockIamAccountService unlockIamAccountService) {
        this.unlockIamAccountService = unlockIamAccountService;
    }

    @PostMapping("/{id}/actions/unlock")
    @PreAuthorize("hasAuthority('sys:user:edit')")
    public ResponseEntity<Void> unlock(
            @PathVariable UUID id, @Valid @RequestBody UnlockRequest request) {
        unlockIamAccountService.unlock(id, request.version());
        return ResponseEntity.noContent().build();
    }

    public record UnlockRequest(@Min(0) int version) {}
}
