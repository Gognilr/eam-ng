package com.plant.eam.iam.web;

import com.plant.eam.iam.app.TerminalAdministrationService;
import com.plant.eam.iam.app.TerminalAdministrationService.CertificateView;
import com.plant.eam.iam.app.TerminalAdministrationService.DeviceView;
import com.plant.eam.iam.app.TerminalAdministrationService.EnrollmentCode;
import com.plant.eam.iam.app.TerminalAdministrationService.IssueEnrollmentCode;
import com.plant.eam.iam.app.TerminalAdministrationService.RegisterDevice;
import com.plant.eam.iam.app.TerminalAdministrationService.UpdateDevice;
import com.plant.eam.iam.app.TerminalAdministrationService.VersionCommand;
import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.Valid;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;
import java.util.List;
import java.util.UUID;
import org.springframework.http.HttpStatus;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/v1/iam/devices")
@PreAuthorize("hasAuthority('ops:device:manage')")
public class TerminalAdministrationController {

    private final TerminalAdministrationService terminals;

    public TerminalAdministrationController(TerminalAdministrationService terminals) {
        this.terminals = terminals;
    }

    @GetMapping
    public List<DeviceView> list() {
        return terminals.list();
    }

    @GetMapping("/{id}")
    public DeviceView get(@PathVariable UUID id) {
        return terminals.get(id);
    }

    @PostMapping
    @ResponseStatus(HttpStatus.CREATED)
    public DeviceView register(@Valid @RequestBody RegisterRequest request) {
        return terminals.register(
                new RegisterDevice(
                        request.deviceNo(),
                        request.name(),
                        request.deviceKind(),
                        request.mode(),
                        request.ownerOrgId(),
                        request.ownerUserId(),
                        request.model(),
                        request.androidVersion(),
                        request.nfcSupported(),
                        request.remark()));
    }

    @PutMapping("/{id}")
    public DeviceView update(@PathVariable UUID id, @Valid @RequestBody UpdateRequest request) {
        return terminals.update(
                id,
                new UpdateDevice(
                        request.version(),
                        request.name(),
                        request.model(),
                        request.androidVersion(),
                        request.nfcSupported(),
                        request.remark()));
    }

    @GetMapping("/{id}/certificates")
    public List<CertificateView> certificates(@PathVariable UUID id) {
        return terminals.certificates(id);
    }

    @PostMapping("/{id}/actions/enroll-code")
    public EnrollmentCode issueEnrollmentCode(
            @PathVariable UUID id, @Valid @RequestBody VersionRequest request) {
        return terminals.issueEnrollmentCode(id, new IssueEnrollmentCode(request.version()));
    }

    @PostMapping("/{id}/actions/disable")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void disable(@PathVariable UUID id, @Valid @RequestBody VersionRequest request) {
        terminals.disable(id, new VersionCommand(request.version()));
    }

    @PostMapping("/{id}/actions/wipe")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void wipe(@PathVariable UUID id, @Valid @RequestBody VersionRequest request) {
        terminals.requestWipe(id, new VersionCommand(request.version()));
    }

    @Schema(name = "IamRegisterDeviceRequest")
    public record RegisterRequest(
            @NotBlank @Pattern(regexp = "[A-Za-z0-9][A-Za-z0-9._-]{0,39}") String deviceNo,
            @NotBlank @Size(max = 100) String name,
            @NotBlank String deviceKind,
            @NotBlank String mode,
            UUID ownerOrgId,
            UUID ownerUserId,
            @Size(max = 100) String model,
            @Size(max = 20) String androidVersion,
            boolean nfcSupported,
            @Size(max = 200) String remark) {}

    @Schema(name = "IamUpdateDeviceRequest")
    public record UpdateRequest(
            @Min(0) int version,
            @NotBlank @Size(max = 100) String name,
            @Size(max = 100) String model,
            @Size(max = 20) String androidVersion,
            boolean nfcSupported,
            @Size(max = 200) String remark) {}

    @Schema(name = "IamDeviceVersionRequest")
    public record VersionRequest(@Min(0) int version) {}
}
