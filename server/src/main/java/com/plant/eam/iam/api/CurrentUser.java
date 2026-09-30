package com.plant.eam.iam.api;

import com.plant.eam.common.security.NavigationItem;
import java.util.List;
import java.util.UUID;

public record CurrentUser(
        UUID id,
        String username,
        UUID personId,
        UUID orgUnitId,
        boolean mustChangePassword,
        List<String> permissions,
        List<NavigationItem> menus,
        UUID deviceId,
        String loginType,
        String deviceKind,
        String deviceMode) {
    public CurrentUser {
        permissions = List.copyOf(permissions);
        menus = List.copyOf(menus);
    }

    public CurrentUser(
            UUID id,
            String username,
            UUID personId,
            UUID orgUnitId,
            boolean mustChangePassword,
            List<String> permissions) {
        this(id, username, personId, orgUnitId, mustChangePassword, permissions, List.of());
    }

    public CurrentUser(
            UUID id,
            String username,
            UUID personId,
            UUID orgUnitId,
            boolean mustChangePassword,
            List<String> permissions,
            List<NavigationItem> menus) {
        this(
                id,
                username,
                personId,
                orgUnitId,
                mustChangePassword,
                permissions,
                menus,
                null,
                "WEB",
                null,
                null);
    }
}
