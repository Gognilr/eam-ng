package com.plant.eam.asset.app;

import static com.plant.eam.asset.app.RunEventAccess.*;

import com.plant.eam.asset.api.*;
import java.time.*;
import java.time.temporal.ChronoUnit;
import java.util.*;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
@Transactional
public class FieldRuntime {
    private final EquipmentApi machines;
    private final RuntimeQueries queries;
    private final RunEventCommands commands;
    private final RunEventSync mobile;
    private final RunEventAccess access;
    private final Clock clock;

    FieldRuntime(
            EquipmentApi machines,
            RuntimeQueries queries,
            RunEventCommands commands,
            RunEventSync mobile,
            RunEventAccess access,
            Clock clock) {
        this.machines = machines;
        this.queries = queries;
        this.commands = commands;
        this.mobile = mobile;
        this.access = access;
        this.clock = clock;
    }

    public record FieldRun(
            UUID equipmentId,
            String code,
            String name,
            String useStatus,
            RuntimeView runtime,
            List<RunEventView> recent) {}

    public FieldRun get(String code) {
        mobile.online();
        var machine = machines.byCode(code.strip()).orElseThrow(RunEventAccess::missing);
        access.requireMobileScope(machine.id());
        var to = OffsetDateTime.now(clock).truncatedTo(ChronoUnit.MICROS);
        var view = queries.statistics(machine.id(), to.minusDays(1), to);
        var recent = queries.list(machine.id(), 1, 20);
        mobile.online();
        access.requireMobileScope(machine.id());
        if (!machine.equals(machines.get(machine.id()))) throw conflict();
        return new FieldRun(
                machine.id(),
                machine.equipCode(),
                machine.name(),
                machine.useStatus(),
                view,
                recent.items());
    }

    public RunEventView record(UUID key, RunEventCreate input) {
        mobile.online();
        if (input == null || input.equipmentId() == null || input.occurredAt() == null) throw bad();
        return commands.online(
                input,
                key,
                () -> {
                    mobile.online();
                    access.requireMobileScope(input.equipmentId());
                });
    }
}
