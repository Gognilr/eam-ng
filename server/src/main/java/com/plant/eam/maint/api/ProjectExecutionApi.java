package com.plant.eam.maint.api;

import java.math.BigDecimal;
import java.time.*;
import java.util.*;

public interface ProjectExecutionApi {
    @io.swagger.v3.oas.annotations.media.Schema(name = "ProjectCost")
    record Cost(UUID id, String category, BigDecimal amount, String basis) {}

    @io.swagger.v3.oas.annotations.media.Schema(name = "ProjectWork")
    record Work(
            UUID id,
            String no,
            String state,
            UUID equipment,
            UUID location,
            UUID project,
            UUID item,
            int version,
            List<Cost> costs,
            boolean costVisible,
            boolean holdReleased) {}

    record Closed(
            UUID order,
            UUID equipment,
            UUID project,
            UUID item,
            UUID completion,
            OffsetDateTime at,
            UUID executor) {}

    UUID create(UUID project, UUID item, UUID equipment, UUID location, String description);

    Work read(UUID id);

    Closed proof(UUID id);

    boolean converted(UUID origin, int version, UUID project, UUID equipment);

    @io.swagger.v3.oas.annotations.media.Schema(name = "ProjectControl")
    record Control(UUID id, String kind, String title, String result, UUID proof) {}

    List<Control> controls(UUID order);

    void progress(
            UUID project,
            UUID item,
            int revision,
            UUID order,
            int version,
            LocalDate day,
            int percent);

    void bindSteps(UUID project, UUID item, UUID order, MaintenanceOrderApi.Task task);

    UUID corrective(UUID project, UUID issue, UUID equipment, UUID location, String title);

    boolean corrects(UUID project, UUID issue, UUID order);
}
