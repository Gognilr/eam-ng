package com.plant.eam.iam.web;

import com.plant.eam.iam.app.CardCredentialService;
import com.plant.eam.iam.app.IssueUserQrCardService;
import com.plant.eam.iam.app.UnlockIamAccountService;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.media.Content;
import io.swagger.v3.oas.annotations.media.Schema;
import io.swagger.v3.oas.annotations.responses.ApiResponse;
import jakarta.validation.Valid;
import jakarta.validation.constraints.Min;
import java.util.UUID;
import org.springframework.http.CacheControl;
import org.springframework.http.MediaType;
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
    private final CardCredentialService cardCredentials;
    private final IssueUserQrCardService qrCards;

    public IamUserAdministrationController(
            UnlockIamAccountService unlockIamAccountService,
            CardCredentialService cardCredentials,
            IssueUserQrCardService qrCards) {
        this.unlockIamAccountService = unlockIamAccountService;
        this.cardCredentials = cardCredentials;
        this.qrCards = qrCards;
    }

    @PostMapping("/{id}/actions/unlock")
    @PreAuthorize("hasAuthority('sys:user:edit')")
    public ResponseEntity<Void> unlock(
            @PathVariable UUID id, @Valid @RequestBody UnlockRequest request) {
        unlockIamAccountService.unlock(id, request.version());
        return ResponseEntity.noContent().build();
    }

    @PostMapping("/{id}/actions/unbind-card")
    @PreAuthorize("hasAuthority('sys:user:edit')")
    public ResponseEntity<Void> unbindCard(
            @PathVariable UUID id, @Valid @RequestBody UnbindCardRequest request) {
        cardCredentials.unbind(id, request.version());
        return ResponseEntity.noContent().build();
    }

    @PostMapping(value = "/{id}/actions/issue-qr", produces = MediaType.APPLICATION_PDF_VALUE)
    @PreAuthorize("hasAuthority('sys:user:edit')")
    @Operation(operationId = "iam_user_issueQr", summary = "签发个人二维码卡片")
    @ApiResponse(
            responseCode = "200",
            description = "一次性 CR80 PDF；不缓存，不持久化",
            content =
                    @Content(
                            mediaType = MediaType.APPLICATION_PDF_VALUE,
                            schema = @Schema(type = "string", format = "binary")))
    public ResponseEntity<byte[]> issueQr(
            @PathVariable UUID id, @Valid @RequestBody IssueQrRequest request) {
        return ResponseEntity.ok()
                .contentType(MediaType.APPLICATION_PDF)
                .cacheControl(CacheControl.noStore())
                .body(qrCards.issue(id, request.version()));
    }

    public record UnlockRequest(@Min(0) int version) {}

    public record UnbindCardRequest(@Min(0) int version) {}

    public record IssueQrRequest(@Min(0) int version) {}
}
