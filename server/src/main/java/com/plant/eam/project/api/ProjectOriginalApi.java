package com.plant.eam.project.api;

import java.util.*;
import java.time.*;
import java.math.BigDecimal;

import com.plant.eam.project.api.ProjectModel.*;
public interface ProjectOriginalApi {
    ProjectView original(UUID id,int expectedVersion);
    void returnAfterHandover(UUID project,UUID item,int version);
}
