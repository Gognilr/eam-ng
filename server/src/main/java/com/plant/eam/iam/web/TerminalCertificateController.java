package com.plant.eam.iam.web;

import com.plant.eam.iam.app.TerminalCertificateService;
import com.plant.eam.iam.app.TerminalCertificateService.CaView;
import com.plant.eam.iam.app.TerminalCertificateService.ImportActiveCa;
import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/v1/iam/ca")
@PreAuthorize("hasAuthority('ops:device:manage')")
public class TerminalCertificateController {

    private final TerminalCertificateService certificates;

    public TerminalCertificateController(TerminalCertificateService certificates) {
        this.certificates = certificates;
    }

    @PutMapping("/active")
    public CaView installActive(@Valid @RequestBody ImportCaRequest request) {
        return certificates.installActiveCa(
                new ImportActiveCa(
                        request.name(),
                        request.certificatePem(),
                        request.chainPem(),
                        request.pkcs8PrivateKeyPem(),
                        request.currentPassword()));
    }

    @Schema(name = "IamImportActiveCaRequest")
    public record ImportCaRequest(
            @NotBlank @Size(max = 100) String name,
            @NotBlank @Size(max = 32768) String certificatePem,
            @NotBlank @Size(max = 65536) String chainPem,
            @NotBlank @Size(max = 16384) String pkcs8PrivateKeyPem,
            @NotBlank @Size(max = 200) String currentPassword) {}
}
