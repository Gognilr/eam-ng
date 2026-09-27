package com.plant.eam.lifecycle.api;

import java.util.List;
import java.util.Map;

public record StateMachineDefinition(
        String docType, Map<String, List<StateTransition>> transitions) {
    public StateMachineDefinition {
        transitions = Map.copyOf(transitions);
    }
}
