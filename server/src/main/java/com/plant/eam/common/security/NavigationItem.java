package com.plant.eam.common.security;

import java.util.List;

/** Visible menu metadata returned with the signed-in user. */
public record NavigationItem(
        String code,
        String parentCode,
        String name,
        String routePath,
        String icon,
        String permissionCode,
        int sort,
        List<NavigationItem> children) {
    public NavigationItem {
        children = List.copyOf(children);
    }
}
