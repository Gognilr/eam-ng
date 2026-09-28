package com.plant.eam.lifecycle.api;

import java.util.List;

public record TransitionExecutionResult<D>(D document, List<StateLogEntry> transitions) {
    public TransitionExecutionResult {
        transitions = List.copyOf(transitions);
    }
}
