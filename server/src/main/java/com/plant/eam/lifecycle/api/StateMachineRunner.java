package com.plant.eam.lifecycle.api;

import java.util.List;
import java.util.Set;

public interface StateMachineRunner {
    StateTransition fire(
            StateMachineDefinition<?> definition,
            String currentState,
            String event,
            Set<String> permissions);

    List<ActionInfo> availableActions(
            StateMachineDefinition<?> definition, String currentState, Set<String> permissions);

    <D> TransitionExecutionResult<D> fire(
            StateMachineDefinition<D> definition,
            D document,
            String event,
            Object params,
            TransitionContext context);

    <D> List<ActionInfo> availableActions(
            StateMachineDefinition<D> definition, D document, TransitionContext context);
}
