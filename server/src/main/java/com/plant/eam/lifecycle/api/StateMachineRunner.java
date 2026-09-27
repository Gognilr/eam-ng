package com.plant.eam.lifecycle.api;

import java.util.List;
import java.util.Set;

public interface StateMachineRunner {
    StateTransition fire(
            StateMachineDefinition definition,
            String currentState,
            String event,
            Set<String> permissions);

    List<ActionInfo> availableActions(
            StateMachineDefinition definition, String currentState, Set<String> permissions);
}
