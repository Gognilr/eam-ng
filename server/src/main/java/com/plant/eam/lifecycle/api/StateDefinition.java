package com.plant.eam.lifecycle.api;

import java.util.List;

public record StateDefinition<D>(
        String code,
        String name,
        List<String> editableSections,
        String approvalGate,
        String stageCode,
        StageRule<D> stageRule,
        TerminalKind terminalKind) {

    public StateDefinition {
        editableSections = List.copyOf(editableSections);
    }

    public static <D> StateDefinition<D> of(String code, String name) {
        return new StateDefinition<>(code, name, List.of(), null, null, null, null);
    }

    public static <D> StateDefinition<D> staged(String code, String name, StageRule<D> rule) {
        return new StateDefinition<>(code, name, List.of(), null, rule.stageCode(), rule, null);
    }

    public static <D> StateDefinition<D> stage(String code, String name, String stageCode) {
        return new StateDefinition<>(code, name, List.of(), null, stageCode, null, null);
    }

    public static <D> StateDefinition<D> terminal(
            String code, String name, TerminalKind terminalKind) {
        return new StateDefinition<>(code, name, List.of(), null, null, null, terminalKind);
    }

    public StateDefinition<D> withEditableSections(List<String> sections) {
        return new StateDefinition<>(
                code, name, sections, approvalGate, stageCode, stageRule, terminalKind);
    }

    public StateDefinition<D> withApprovalGate(String gate) {
        return new StateDefinition<>(
                code, name, editableSections, gate, stageCode, stageRule, terminalKind);
    }
}
