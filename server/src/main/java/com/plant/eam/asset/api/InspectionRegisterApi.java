package com.plant.eam.asset.api;

import java.time.*;
import java.util.*;

public interface InspectionRegisterApi {
    record Outcome(
            UUID task,
            UUID equipment,
            UUID registration,
            int version,
            LocalDate date,
            String agency,
            String conclusion,
            String grade,
            LocalDate next,
            String report,
            boolean periodic) {}

    boolean confirm(EquipmentUseStatusChanged event);

    String registrationKind(UUID equipment);

    void record(Outcome result);

    boolean blocked(UUID equipment);
}
