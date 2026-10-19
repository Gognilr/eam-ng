package com.plant.eam.common.security;

import java.io.Serial;
import java.io.Serializable;
import java.util.Collection;
import java.util.List;
import java.util.UUID;
import org.springframework.security.core.GrantedAuthority;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.core.userdetails.UserDetails;

public final class UserPrincipal implements UserDetails, Serializable {

    @Serial private static final long serialVersionUID = 1L;

    private final UUID userId;
    private final UUID personId;
    private final UUID orgUnitId;
    private final String username;
    private final boolean mustChangePassword;
    private final long authorizationVersion;
    private final List<GrantedAuthority> authorities;
    private final UUID deviceId;
    private final String loginType;
    private final String deviceKind;
    private final String deviceMode;

    public UserPrincipal(
            UUID userId,
            UUID personId,
            UUID orgUnitId,
            String username,
            boolean mustChangePassword,
            Collection<String> permissions) {
        this(userId, personId, orgUnitId, username, mustChangePassword, -1, permissions);
    }

    public UserPrincipal(
            UUID userId,
            UUID personId,
            UUID orgUnitId,
            String username,
            boolean mustChangePassword,
            long authorizationVersion,
            Collection<String> permissions) {
        this(
                userId,
                personId,
                orgUnitId,
                username,
                mustChangePassword,
                authorizationVersion,
                permissions,
                null,
                "WEB",
                null,
                null);
    }

    public UserPrincipal(
            UUID userId,
            UUID personId,
            UUID orgUnitId,
            String username,
            boolean mustChangePassword,
            long authorizationVersion,
            Collection<String> permissions,
            UUID deviceId,
            String loginType,
            String deviceKind,
            String deviceMode) {
        this.userId = userId;
        this.personId = personId;
        this.orgUnitId = orgUnitId;
        this.username = username;
        this.mustChangePassword = mustChangePassword;
        this.authorizationVersion = authorizationVersion;
        this.deviceId = deviceId;
        this.loginType = loginType;
        this.deviceKind = deviceKind;
        this.deviceMode = deviceMode;
        this.authorities =
                permissions.stream()
                        .distinct()
                        .map(SimpleGrantedAuthority::new)
                        .map(GrantedAuthority.class::cast)
                        .toList();
    }

    public UUID userId() {
        return userId;
    }

    public UUID personId() {
        return personId;
    }

    public UUID orgUnitId() {
        return orgUnitId;
    }

    public boolean mustChangePassword() {
        return mustChangePassword;
    }

    public long authorizationVersion() {
        return authorizationVersion;
    }

    public UUID deviceId() {
        return deviceId;
    }

    public String loginType() {
        return loginType;
    }

    public String deviceKind() {
        return deviceKind;
    }

    public String deviceMode() {
        return deviceMode;
    }

    @Override
    public Collection<? extends GrantedAuthority> getAuthorities() {
        return authorities;
    }

    @Override
    public String getPassword() {
        return null;
    }

    @Override
    public String getUsername() {
        return username;
    }

    @Override
    public boolean isAccountNonExpired() {
        return true;
    }

    @Override
    public boolean isAccountNonLocked() {
        return true;
    }

    @Override
    public boolean isCredentialsNonExpired() {
        return true;
    }

    @Override
    public boolean isEnabled() {
        return true;
    }
}
