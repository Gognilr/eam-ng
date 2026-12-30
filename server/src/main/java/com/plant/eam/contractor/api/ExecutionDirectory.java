package com.plant.eam.contractor.api;

import java.util.*;

public interface ExecutionDirectory {
    record CompanyChoice(UUID id, String name, UUID linkedOrgId) {}

    List<CompanyChoice> choices(UUID order, UUID owner, String specialty);

    default List<CompanyChoice> repairChoices(UUID order, UUID owner, String specialty) {
        return List.of();
    }

    boolean assigned(UUID order, UUID company, UUID owner, String specialty, UUID organization);
}
