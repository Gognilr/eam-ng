package com.plant.eam.contractor.api;

import java.util.UUID;

public interface ViolationBalanceApi {
    int confirmed(
            UUID company, UUID person, UUID source, String category, String level, String behavior);

    void requirePair(UUID company, UUID person);

    boolean matches(UUID company, UUID person, UUID source, int points, boolean reversed);

    void reverse(UUID company, UUID person, UUID source, int points);
}
