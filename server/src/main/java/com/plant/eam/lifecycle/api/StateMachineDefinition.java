package com.plant.eam.lifecycle.api;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.function.BiFunction;
import java.util.function.Function;

/** Immutable status-machine definition owned by the document's business module. */
public final class StateMachineDefinition<D> {

    private final String docType;
    private final Function<D, String> stateReader;
    private final BiFunction<D, String, D> stateWriter;
    private final Function<D, java.util.UUID> docIdReader;
    private final Function<D, String> docNoReader;
    private final Map<String, StateDefinition<D>> states;
    private final List<StateTransitionDefinition<D>> executableTransitions;
    private final Map<String, List<StateTransition>> transitions;

    /**
     * Compatibility constructor used by existing callers while they migrate to executable
     * definitions.
     */
    public StateMachineDefinition(String docType, Map<String, List<StateTransition>> transitions) {
        this.docType = Objects.requireNonNull(docType);
        this.stateReader = null;
        this.stateWriter = null;
        this.docIdReader = null;
        this.docNoReader = null;
        this.states = Map.of();
        this.executableTransitions = List.of();
        Map<String, List<StateTransition>> copied = new LinkedHashMap<>();
        transitions.forEach((state, actions) -> copied.put(state, List.copyOf(actions)));
        this.transitions = Map.copyOf(copied);
    }

    private StateMachineDefinition(
            String docType,
            Function<D, String> stateReader,
            BiFunction<D, String, D> stateWriter,
            Function<D, java.util.UUID> docIdReader,
            Function<D, String> docNoReader,
            Map<String, StateDefinition<D>> states,
            List<StateTransitionDefinition<D>> transitions) {
        this.docType = Objects.requireNonNull(docType);
        this.stateReader = Objects.requireNonNull(stateReader);
        this.stateWriter = Objects.requireNonNull(stateWriter);
        this.docIdReader = Objects.requireNonNull(docIdReader);
        this.docNoReader = Objects.requireNonNull(docNoReader);
        this.states = Map.copyOf(states);
        this.executableTransitions = List.copyOf(transitions);
        this.transitions = Map.of();
        validate();
    }

    public static <D> Builder<D> builder(
            String docType,
            Function<D, String> stateReader,
            BiFunction<D, String, D> stateWriter,
            Function<D, java.util.UUID> docIdReader,
            Function<D, String> docNoReader) {
        return new Builder<>(docType, stateReader, stateWriter, docIdReader, docNoReader);
    }

    public String docType() {
        return docType;
    }

    /** Legacy transition map for callers using the original transition selector. */
    public Map<String, List<StateTransition>> transitions() {
        return transitions;
    }

    public boolean executable() {
        return stateReader != null;
    }

    public String stateOf(D document) {
        return stateReader.apply(document);
    }

    public D withState(D document, String state) {
        return stateWriter.apply(document, state);
    }

    public java.util.UUID docIdOf(D document) {
        return docIdReader.apply(document);
    }

    public String docNoOf(D document) {
        return docNoReader.apply(document);
    }

    public StateDefinition<D> state(String code) {
        return states.get(code);
    }

    public List<StateTransitionDefinition<D>> transitionsFrom(String state) {
        return executableTransitions.stream()
                .filter(transition -> transition.sourceState().equals(state))
                .toList();
    }

    public List<StateTransitionDefinition<D>> executableTransitions() {
        return executableTransitions;
    }

    private void validate() {
        if (docType.isBlank() || states.isEmpty()) {
            throw new IllegalArgumentException("状态机必须声明单据类型和状态");
        }
        Map<String, java.util.Set<String>> events = new LinkedHashMap<>();
        Map<String, Long> stagePassCounts = new LinkedHashMap<>();
        for (StateTransitionDefinition<D> transition : executableTransitions) {
            if (!states.containsKey(transition.sourceState())) {
                throw new IllegalArgumentException("转换来源状态未声明");
            }
            if (!transition.returnToPreviousStage()
                    && !states.containsKey(transition.targetState())) {
                throw new IllegalArgumentException("转换目标状态未声明");
            }
            if (!events.computeIfAbsent(
                            transition.sourceState(), ignored -> new java.util.HashSet<>())
                    .add(transition.event())) {
                throw new IllegalArgumentException("同一状态的转换事件编码重复");
            }
            if (transition.stagePass()) {
                StateDefinition<D> source = states.get(transition.sourceState());
                if (source.stageRule() == null) {
                    throw new IllegalArgumentException("只有配置阶段规则的状态才能声明自动通过转换");
                }
                stagePassCounts.merge(transition.sourceState(), 1L, Long::sum);
            }
        }
        for (StateDefinition<D> state : states.values()) {
            if (state.code().isBlank() || state.name().isBlank()) {
                throw new IllegalArgumentException("状态编码和名称不能为空");
            }
            if (state.terminalKind() != null && !transitionsFrom(state.code()).isEmpty()) {
                throw new IllegalArgumentException("终态不能声明可执行转换");
            }
            if (state.stageRule() != null && stagePassCounts.getOrDefault(state.code(), 0L) != 1L) {
                throw new IllegalArgumentException("启用阶段规则的状态必须且只能声明一个自动通过转换");
            }
        }
    }

    public static final class Builder<D> {
        private final String docType;
        private final Function<D, String> stateReader;
        private final BiFunction<D, String, D> stateWriter;
        private final Function<D, java.util.UUID> docIdReader;
        private final Function<D, String> docNoReader;
        private final Map<String, StateDefinition<D>> states = new LinkedHashMap<>();
        private final List<StateTransitionDefinition<D>> transitions = new ArrayList<>();

        private Builder(
                String docType,
                Function<D, String> stateReader,
                BiFunction<D, String, D> stateWriter,
                Function<D, java.util.UUID> docIdReader,
                Function<D, String> docNoReader) {
            this.docType = docType;
            this.stateReader = stateReader;
            this.stateWriter = stateWriter;
            this.docIdReader = docIdReader;
            this.docNoReader = docNoReader;
        }

        public Builder<D> state(StateDefinition<D> state) {
            if (states.putIfAbsent(state.code(), state) != null) {
                throw new IllegalArgumentException("状态编码重复");
            }
            return this;
        }

        public Builder<D> transition(StateTransitionDefinition<D> transition) {
            transitions.add(transition);
            return this;
        }

        public StateMachineDefinition<D> build() {
            return new StateMachineDefinition<>(
                    docType,
                    stateReader,
                    stateWriter,
                    docIdReader,
                    docNoReader,
                    states,
                    transitions);
        }
    }
}
