package com.plant.eam.authz.web;

import com.plant.eam.authz.app.RoleManagementService;
import com.plant.eam.authz.app.RoleManagementService.CreateRoleCommand;
import com.plant.eam.authz.app.RoleManagementService.CreateUserRoleCommand;
import com.plant.eam.authz.app.RoleManagementService.PermissionNode;
import com.plant.eam.authz.app.RoleManagementService.ReplacePermissionsCommand;
import com.plant.eam.authz.app.RoleManagementService.ReplacePostsCommand;
import com.plant.eam.authz.app.RoleManagementService.RevokeUserRoleCommand;
import com.plant.eam.authz.app.RoleManagementService.RoleView;
import com.plant.eam.authz.app.RoleManagementService.ScopeRuleCommand;
import com.plant.eam.authz.app.RoleManagementService.ScopeRuleView;
import com.plant.eam.authz.app.RoleManagementService.SimulationResult;
import com.plant.eam.authz.app.RoleManagementService.UpdateRoleCommand;
import com.plant.eam.authz.app.RoleManagementService.UserRoleView;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.PositiveOrZero;
import jakarta.validation.constraints.Size;
import java.time.LocalDate;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import org.springframework.http.HttpStatus;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/v1/authz")
@PreAuthorize("hasAuthority('sys:role:edit')")
public class AuthzController {

    private final RoleManagementService roleManagementService;

    public AuthzController(RoleManagementService roleManagementService) {
        this.roleManagementService = roleManagementService;
    }

    @GetMapping("/roles")
    public List<RoleView> roles() {
        return roleManagementService.roles();
    }

    @PostMapping("/roles")
    @ResponseStatus(HttpStatus.CREATED)
    public RoleView createRole(@Valid @RequestBody CreateRoleRequest request) {
        return roleManagementService.createRole(
                new CreateRoleCommand(request.code(), request.name(), request.description()));
    }

    @GetMapping("/roles/{id}")
    public RoleView role(@PathVariable UUID id) {
        return roleManagementService.role(id);
    }

    @PutMapping("/roles/{id}")
    public RoleView updateRole(
            @PathVariable UUID id, @Valid @RequestBody UpdateRoleRequest request) {
        return roleManagementService.updateRole(
                id,
                new UpdateRoleCommand(request.version(), request.name(), request.description()));
    }

    @DeleteMapping("/roles/{id}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void disableRole(@PathVariable UUID id, @RequestParam long version) {
        roleManagementService.disableRole(id, version);
    }

    @GetMapping("/roles/{id}/permissions")
    public List<String> rolePermissions(@PathVariable UUID id) {
        return roleManagementService.rolePermissionCodes(id);
    }

    @PutMapping("/roles/{id}/permissions")
    public List<String> replaceRolePermissions(
            @PathVariable UUID id, @Valid @RequestBody ReplacePermissionsRequest request) {
        return roleManagementService.replaceRolePermissions(
                id, new ReplacePermissionsCommand(request.version(), request.permissionCodes()));
    }

    @GetMapping("/roles/{id}/scope-rules")
    public List<ScopeRuleView> scopeRules(@PathVariable UUID id) {
        return roleManagementService.scopeRules(id);
    }

    @PostMapping("/roles/{id}/scope-rules")
    @ResponseStatus(HttpStatus.CREATED)
    public ScopeRuleView createScopeRule(
            @PathVariable UUID id, @Valid @RequestBody ScopeRuleRequest request) {
        return roleManagementService.createScopeRule(id, request.toCommand(0));
    }

    @PutMapping("/roles/{id}/scope-rules/{ruleId}")
    public ScopeRuleView updateScopeRule(
            @PathVariable UUID id,
            @PathVariable UUID ruleId,
            @Valid @RequestBody ScopeRuleRequest request) {
        return roleManagementService.updateScopeRule(
                id, ruleId, request.toCommand(request.version()));
    }

    @DeleteMapping("/roles/{id}/scope-rules/{ruleId}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void disableScopeRule(
            @PathVariable UUID id, @PathVariable UUID ruleId, @RequestParam long version) {
        roleManagementService.disableScopeRule(id, ruleId, version);
    }

    @GetMapping("/roles/{id}/posts")
    public List<UUID> rolePosts(@PathVariable UUID id) {
        return roleManagementService.rolePostIds(id);
    }

    @PutMapping("/roles/{id}/posts")
    public List<UUID> replaceRolePosts(
            @PathVariable UUID id, @Valid @RequestBody ReplacePostsRequest request) {
        return roleManagementService.replaceRolePosts(
                id, new ReplacePostsCommand(request.version(), request.postIds()));
    }

    @GetMapping("/permissions")
    public List<PermissionNode> permissionTree() {
        return roleManagementService.permissionTree();
    }

    @GetMapping("/user-roles")
    public List<UserRoleView> userRoles(@RequestParam(required = false) UUID userId) {
        return roleManagementService.userRoles(userId);
    }

    @PostMapping("/user-roles")
    @ResponseStatus(HttpStatus.CREATED)
    public UserRoleView createUserRole(@Valid @RequestBody CreateUserRoleRequest request) {
        return roleManagementService.createUserRole(
                new CreateUserRoleCommand(
                        request.userId(),
                        request.roleId(),
                        request.validFrom(),
                        request.validTo(),
                        request.reason()));
    }

    @DeleteMapping("/user-roles/{id}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void revokeUserRole(
            @PathVariable UUID id, @Valid @RequestBody RevokeUserRoleRequest request) {
        roleManagementService.revokeUserRole(
                id, new RevokeUserRoleCommand(request.version(), request.reason()));
    }

    @PostMapping("/simulate")
    public SimulationResult simulate(@Valid @RequestBody SimulationRequest request) {
        return roleManagementService.simulate(request.userId(), request.docType());
    }

    public record CreateRoleRequest(
            @NotBlank @Size(max = 50) String code,
            @NotBlank @Size(max = 100) String name,
            @Size(max = 300) String description) {}

    public record UpdateRoleRequest(
            @PositiveOrZero long version,
            @NotBlank @Size(max = 100) String name,
            @Size(max = 300) String description) {}

    public record ReplacePermissionsRequest(
            @PositiveOrZero long version, @NotNull Set<String> permissionCodes) {}

    public record ReplacePostsRequest(@PositiveOrZero long version, @NotNull Set<UUID> postIds) {}

    public record ScopeRuleRequest(
            @PositiveOrZero long version,
            @NotBlank String access,
            List<String> docTypes,
            @NotBlank String orgScope,
            List<UUID> orgIds,
            @NotBlank String specialtyScope,
            List<String> specialtyCodes,
            @NotBlank String domainScope,
            List<String> domainCodes,
            @Size(max = 200) String remark) {
        ScopeRuleCommand toCommand(long value) {
            return new ScopeRuleCommand(
                    value,
                    access,
                    docTypes,
                    orgScope,
                    orgIds,
                    specialtyScope,
                    specialtyCodes,
                    domainScope,
                    domainCodes,
                    remark);
        }
    }

    public record CreateUserRoleRequest(
            @NotNull UUID userId,
            @NotNull UUID roleId,
            @NotNull LocalDate validFrom,
            LocalDate validTo,
            @NotBlank @Size(max = 200) String reason) {}

    public record RevokeUserRoleRequest(
            @PositiveOrZero long version, @NotBlank @Size(max = 200) String reason) {}

    public record SimulationRequest(
            @NotNull UUID userId, @NotBlank @Size(max = 40) String docType) {}
}
