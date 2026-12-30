package com.plant.eam.specialty.api;

import java.time.*;
import java.util.*;

public interface EnergyApi {
    record EnergyPlan(
            UUID order,
            String kind,
            String point,
            String circuit,
            String selector,
            String impact,
            UUID origin,
            String instruction,
            List<String> steps,
            Instant due,
            String grade) {}

    record Interrupted(UUID document, Instant occurredAt) {}

    record EnergyCreate(UUID operation, EnergyPlan plan) {}

    record EnergyAction(
            UUID operation,
            int version,
            String note,
            String outcome,
            String lockNo,
            String tagNo) {}

    record EnergyCommand(EnergyAction input, String pin) {
        public String toString() {
            return "专业办理凭据已隐藏";
        }
    }

    record EnergyStep(
            String action,
            UUID user,
            UUID person,
            UUID authority,
            Instant time,
            UUID signature,
            EnergyAction result) {}

    class EnergyFile {
        public UUID id, equipment, location, creator;
        public int version;
        public String number, status;
        public EnergyPlan plan;
        public List<String> sequence;
        public List<EnergyStep> log = new ArrayList<>();
        public Instant removed, restored;
    }

    record EnergyView(EnergyFile file, List<String> availableActions, Instant asOf) {}

    Optional<EnergyFile> visible(UUID id);

    EnergyFile original(UUID id);

    List<EnergyFile> forOrder(UUID order);

    void serialize();
}
