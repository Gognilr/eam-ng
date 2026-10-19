package com.plant.eam.iam.web;

import com.plant.eam.iam.app.CardCredentialService;
import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.Valid;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;
import java.util.UUID;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/mapi/v1/iam/cards")
public class MobileCardController {

    private final CardCredentialService credentials;

    public MobileCardController(CardCredentialService credentials) {
        this.credentials = credentials;
    }

    @PostMapping("/bind")
    @PreAuthorize("hasAuthority('sys:user:edit')")
    public ResponseEntity<Void> bind(@Valid @RequestBody BindCardRequest request) {
        credentials.bindFromCurrentTerminal(request.userId(), request.version(), request.uid());
        return ResponseEntity.noContent().build();
    }

    @Schema(name = "IamMobileCardBindRequest")
    public record BindCardRequest(
            @NotNull UUID userId, @Min(0) int version, @NotBlank @Size(max = 128) String uid) {}
}
