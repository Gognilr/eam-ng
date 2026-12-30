package com.plant.eam.maint.api;

import java.math.BigDecimal;
import java.time.*;
import java.util.*;

public interface MaintenanceOrderApi {
    @io.swagger.v3.oas.annotations.media.Schema(name = "PmOperation")
    record Operation(
            UUID id,
            String section,
            String text,
            String standard,
            boolean measured,
            BigDecimal lower,
            BigDecimal upper,
            String control,
            boolean acceptance) {}

    @io.swagger.v3.oas.annotations.media.Schema(name = "PmRequirement")
    record Requirement(String code, String name, String unit, BigDecimal quantity) {}

    @io.swagger.v3.oas.annotations.media.Schema(name = "PmTask")
    record Task(
            UUID source,
            UUID procedure,
            String title,
            BigDecimal hours,
            BigDecimal cost,
            List<String> permits,
            List<Operation> steps,
            List<Requirement> parts) {}

    @io.swagger.v3.oas.annotations.media.Schema(name = "PmOrder")
    record Order(
            UUID key,
            UUID creator,
            UUID equipment,
            String type,
            List<Task> tasks,
            UUID executor,
            LocalDate start,
            LocalDate end) {}

    @io.swagger.v3.oas.annotations.media.Schema(name = "PmProgress")
    record Progress(UUID id, UUID equipment, String status, OffsetDateTime at, int version)
            implements com.plant.eam.common.api.DomainEvent {}

    @io.swagger.v3.oas.annotations.media.Schema(name = "PmOrigin")
    record Origin(UUID backlog, Order maintenance) {}

    WorkOrderApi.Result createAndSubmit(Order plan);

    Origin origin(UUID id);

    boolean inProgress(UUID equipment);

    boolean cancellable(UUID order, UUID user);

    void cancel(UUID order, UUID applicant, UUID approval, String reason);

    boolean proven(Progress event);

    Optional<OffsetDateTime> completion(Progress closed);
}
