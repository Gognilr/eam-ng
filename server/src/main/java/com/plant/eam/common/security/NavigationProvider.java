package com.plant.eam.common.security;

import java.util.Collection;
import java.util.List;
import java.util.UUID;

/** Returns module menus filtered against the user's active permission points. */
public interface NavigationProvider {
    List<NavigationItem> menus(UUID userId, Collection<String> permissions);
}
