package com.plant.eam.iam.web;

import com.plant.eam.iam.app.TerminalAdministrationService;
import com.plant.eam.iam.app.TerminalCertificateService;
import com.plant.eam.iam.app.TerminalCertificateService.EnrollmentRequest;
import com.plant.eam.iam.app.TerminalCertificateService.EnrollmentResponse;
import com.plant.eam.iam.app.TerminalCertificateService.RenewalRequest;
import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/mapi/v1/iam/devices")
public class MobileDeviceController {

    private final TerminalCertificateService certificates;
    private final TerminalAdministrationService terminals;

    public MobileDeviceController(
            TerminalCertificateService certificates, TerminalAdministrationService terminals) {
        this.certificates = certificates;
        this.terminals = terminals;
    }

    @PostMapping("/enroll")
    public EnrollmentResponse enroll(@Valid @RequestBody EnrollRequest request) {
        return certificates.enroll(
                new EnrollmentRequest(
                        request.enrollCode(),
                        request.csrPem(),
                        request.model(),
                        request.androidVersion(),
                        request.nfcSupported()));
    }

    @PostMapping("/renew")
    public EnrollmentResponse renew(@Valid @RequestBody RenewRequest request) {
        return certificates.renew(new RenewalRequest(request.csrPem()));
    }

    @PostMapping("/wiped")
    public ResponseEntity<Void> confirmWiped() {
        terminals.confirmWiped();
        return ResponseEntity.noContent().build();
    }

    @Schema(name = "IamDeviceEnrollRequest")
    public record EnrollRequest(
            @NotBlank @Size(max = 100) String enrollCode,
            @NotBlank @Size(max = 32768) String csrPem,
            @Size(max = 100) String model,
            @Size(max = 20) String androidVersion,
            boolean nfcSupported) {}

    @Schema(name = "IamDeviceRenewRequest")
    public record RenewRequest(@NotBlank @Size(max = 32768) String csrPem) {}
}
