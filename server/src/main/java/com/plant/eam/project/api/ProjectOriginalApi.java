package com.plant.eam.project.api;

import com.plant.eam.project.api.ProjectModel.*;
import java.time.*;
import java.util.*;

public interface ProjectOriginalApi {
    ProjectView original(UUID id, int expectedVersion);

    void returnAfterHandover(UUID project, UUID item, int version);
}
