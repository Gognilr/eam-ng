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
    private final List<GrantedAuthority> authorities;

    public UserPrincipal(
            UUID userId,
            UUID personId,
            UUID orgUnitId,
            String username,
            boolean mustChangePassword,
            Collection<String> permissions) {
        this.userId = userId;
        this.personId = personId;
        this.orgUnitId = orgUnitId;
        this.username = username;
        this.mustChangePassword = mustChangePassword;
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
