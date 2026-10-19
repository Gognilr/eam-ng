package com.plant.eam.lifecycle.app;

import com.plant.eam.common.CommonErrors;
import com.plant.eam.common.api.BizException;
import com.plant.eam.lifecycle.api.ActionInfo;
import com.plant.eam.lifecycle.api.DocStateChanged;
import com.plant.eam.lifecycle.api.GuardResult;
import com.plant.eam.lifecycle.api.StageRule;
import com.plant.eam.lifecycle.api.StateDefinition;
import com.plant.eam.lifecycle.api.StateLogApi;
import com.plant.eam.lifecycle.api.StateLogEntry;
import com.plant.eam.lifecycle.api.StateMachineDefinition;
import com.plant.eam.lifecycle.api.StateMachineRunner;
import com.plant.eam.lifecycle.api.StateTransition;
import com.plant.eam.lifecycle.api.StateTransitionDefinition;
import com.plant.eam.lifecycle.api.TransitionContext;
import com.plant.eam.lifecycle.api.TransitionExecutionResult;
import com.plant.eam.lifecycle.api.TransitionReturn;
import com.plant.eam.lifecycle.domain.LifecycleErrors;
import com.plant.eam.rule.api.Decision;
import com.plant.eam.rule.api.Facts;
import com.plant.eam.rule.api.RuleEngine;
import java.time.Clock;
import java.time.OffsetDateTime;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.databind.ObjectMapper;

@Service
public class LifecycleService implements StateMachineRunner {

    private final StateLogApi stateLogApi;
    private final RuleEngine ruleEngine;
    private final ApplicationEventPublisher eventPublisher;
    private final Clock clock;
    private final ObjectMapper objectMapper;

    public LifecycleService(
            StateLogApi stateLogApi,
            RuleEngine ruleEngine,
            ApplicationEventPublisher eventPublisher,
            Clock clock,
            ObjectMapper objectMapper) {
        this.stateLogApi = stateLogApi;
        this.ruleEngine = ruleEngine;
        this.eventPublisher = eventPublisher;
        this.clock = clock;
        this.objectMapper = objectMapper;
    }

    /** Compatibility selector retained while existing modules migrate to executable definitions. */
    @Override
    public StateTransition fire(
            StateMachineDefinition<?> definition,
            String currentState,
            String event,
            Set<String> permissions) {
        StateTransition transition =
                definition.transitions().getOrDefault(currentState, List.of()).stream()
                        .filter(candidate -> candidate.event().equals(event))
                        .findFirst()
                        .orElseThrow(() -> new BizException(LifecycleErrors.ACTION_NOT_ALLOWED));
        if (transition.permissionCode() != null
                && !permissions.contains(transition.permissionCode())) {
            throw new BizException(CommonErrors.ACCESS_DENIED);
        }
        return transition;
    }

    @Override
    public List<ActionInfo> availableActions(
            StateMachineDefinition<?> definition, String currentState, Set<String> permissions) {
        return definition.transitions().getOrDefault(currentState, List.of()).stream()
                .filter(
                        transition ->
                                transition.permissionCode() == null
                                        || permissions.contains(transition.permissionCode()))
                .map(
                        transition ->
                                new ActionInfo(
                                        transition.actionCode(),
                                        transition.actionName(),
                                        transition.actionName(),
                                        transition.requiresComment()))
                .toList();
    }

    @Override
    @Transactional
    public <D> TransitionExecutionResult<D> fire(
            StateMachineDefinition<D> definition,
            D document,
            String event,
            Object params,
            TransitionContext context) {
        requireExecutable(definition);
        if (document == null
                || context.docId() == null
                || !context.docId().equals(definition.docIdOf(document))) {
            throw new BizException(CommonErrors.NOT_FOUND);
        }
        String currentState = definition.stateOf(document);
        StateTransitionDefinition<D> transition =
                definition.transitionsFrom(currentState).stream()
                        .filter(
                                candidate ->
                                        candidate.event().equals(event) && !candidate.stagePass())
                        .findFirst()
                        .orElseThrow(() -> new BizException(LifecycleErrors.ACTION_NOT_ALLOWED));

        List<StateLogEntry> changes = new ArrayList<>();
        D changed =
                executeTransition(
                        definition,
                        document,
                        transition,
                        params,
                        context,
                        context.automatic(),
                        false,
                        null,
                        changes);
        Set<String> visitedSkippedStages = new HashSet<>();
        while (true) {
            StateDefinition<D> state = definition.state(definition.stateOf(changed));
            StageRule<D> stageRule = state == null ? null : state.stageRule();
            if (stageRule == null) break;
            UUID pinnedVersion = context.pinnedRuleVersions().get(stageRule.ruleTypeCode());
            if (pinnedVersion == null) {
                throw new BizException(LifecycleErrors.STAGE_RULE_INVALID, "缺少阶段规则集的固定版本");
            }
            Facts facts;
            try {
                facts = stageRule.factsProvider().apply(changed);
            } catch (RuntimeException exception) {
                throw new BizException(LifecycleErrors.STAGE_RULE_INVALID, "无法构造阶段规则事实");
            }
            if (facts == null) {
                throw new BizException(LifecycleErrors.STAGE_RULE_INVALID, "阶段规则事实不能为空");
            }
            Decision decision = ruleEngine.evaluate(stageRule.ruleTypeCode(), pinnedVersion, facts);
            Object enabledValue =
                    decision == null ? null : decision.outputs().get(stageRule.outputKey());
            if (decision == null
                    || !pinnedVersion.equals(decision.versionId())
                    || !(enabledValue instanceof Boolean enabled)) {
                throw new BizException(LifecycleErrors.STAGE_RULE_INVALID, "阶段规则缺少匹配版本或布尔输出");
            }
            if (enabled) break;
            if (!visitedSkippedStages.add(stageRule.stageCode())) {
                throw new BizException(LifecycleErrors.STAGE_RULE_INVALID, "阶段自动通过形成循环");
            }
            StateTransitionDefinition<D> passTransition =
                    definition.transitionsFrom(state.code()).stream()
                            .filter(StateTransitionDefinition::stagePass)
                            .findFirst()
                            .orElseThrow(
                                    () ->
                                            new BizException(
                                                    LifecycleErrors.STAGE_RULE_INVALID,
                                                    "阶段缺少唯一通过转换"));
            String ruleRefs = ruleReferences(stageRule, decision);
            changed =
                    executeTransition(
                            definition,
                            changed,
                            passTransition,
                            null,
                            context,
                            true,
                            true,
                            ruleRefs,
                            changes);
        }
        return new TransitionExecutionResult<>(changed, changes);
    }

    @Override
    @Transactional(readOnly = true)
    public <D> List<ActionInfo> availableActions(
            StateMachineDefinition<D> definition, D document, TransitionContext context) {
        requireExecutable(definition);
        if (document == null
                || context.docId() == null
                || !context.docId().equals(definition.docIdOf(document))) {
            throw new BizException(CommonErrors.NOT_FOUND);
        }
        String state = definition.stateOf(document);
        return definition.transitionsFrom(state).stream()
                .filter(transition -> !transition.stagePass())
                .filter(
                        transition ->
                                transition.permissionCode() == null
                                        || context.permissions()
                                                .contains(transition.permissionCode()))
                .filter(transition -> !transition.onlineOnly() || context.online())
                .filter(transition -> guardAllows(transition.lightGuard(), document))
                .map(
                        transition ->
                                new ActionInfo(
                                        transition.actionCode(),
                                        transition.actionName(),
                                        transition.actionName(),
                                        transition.requiresComment()))
                .toList();
    }

    private <D> D executeTransition(
            StateMachineDefinition<D> definition,
            D document,
            StateTransitionDefinition<D> transition,
            Object params,
            TransitionContext context,
            boolean auto,
            boolean skipped,
            String ruleRefs,
            List<StateLogEntry> changes) {
        if (!auto
                && transition.permissionCode() != null
                && !context.permissions().contains(transition.permissionCode())) {
            throw new BizException(CommonErrors.ACCESS_DENIED);
        }
        if (transition.onlineOnly() && !context.online()) {
            throw new BizException(LifecycleErrors.ONLINE_REQUIRED);
        }
        if (!auto
                && transition.requiresComment()
                && (context.comment() == null || context.comment().isBlank())) {
            throw new BizException(LifecycleErrors.COMMENT_REQUIRED);
        }
        GuardResult fullGuardResult =
                transition.fullGuard() == null
                        ? GuardResult.allow()
                        : transition.fullGuard().check(document);
        if (fullGuardResult == null || !fullGuardResult.allowed()) {
            throw new BizException(
                    LifecycleErrors.GUARD_REJECTED,
                    fullGuardResult == null || fullGuardResult.reason() == null
                            ? "完整守卫未通过"
                            : fullGuardResult.reason());
        }

        String fromState = definition.stateOf(document);
        String targetState =
                transition.returnToPreviousStage()
                        ? returnTarget(definition, context, transition, params, fromState)
                        : transition.targetState();
        D acted = transition.action().apply(document, params);
        if (acted == null) {
            throw new BizException(LifecycleErrors.GUARD_REJECTED, "状态机动作不能返回空单据");
        }
        D changed = definition.withState(acted, targetState);
        StateDefinition<D> target = definition.state(targetState);
        OffsetDateTime now = OffsetDateTime.now(clock);
        StateLogEntry entry =
                new StateLogEntry(
                        definition.docType(),
                        context.docId(),
                        fromState,
                        targetState,
                        transition.event(),
                        skipped,
                        auto,
                        auto ? null : context.comment(),
                        context.operatorId(),
                        context.operatorName(),
                        ruleRefs,
                        now);
        stateLogApi.append(entry);
        changes.add(entry);
        eventPublisher.publishEvent(
                new DocStateChanged(
                        definition.docType(),
                        context.docId(),
                        definition.docNoOf(changed),
                        fromState,
                        targetState,
                        target == null ? null : target.terminalKind(),
                        now));
        return changed;
    }

    private <D> String returnTarget(
            StateMachineDefinition<D> definition,
            TransitionContext context,
            StateTransitionDefinition<D> transition,
            Object params,
            String currentState) {
        if (!(params instanceof TransitionReturn command)
                || command.targetState() == null
                || command.targetState().isBlank()) {
            throw new BizException(LifecycleErrors.RETURN_TARGET_INVALID);
        }
        String target = command.targetState();
        StateDefinition<D> targetDefinition = definition.state(target);
        if (targetDefinition == null
                || targetDefinition.stageCode() == null
                || target.equals(currentState)) {
            throw new BizException(LifecycleErrors.RETURN_TARGET_INVALID);
        }
        List<StateLogEntry> history =
                stateLogApi.forDocument(definition.docType(), context.docId());
        int currentIndex = -1;
        for (int index = history.size() - 1; index >= 0; index--) {
            if (history.get(index).toState().equals(currentState)) {
                currentIndex = index;
                break;
            }
        }
        if (currentIndex <= 0) throw new BizException(LifecycleErrors.RETURN_TARGET_INVALID);
        boolean entered = false;
        boolean passed = false;
        boolean skippedStage = false;
        for (int index = 0; index <= currentIndex; index++) {
            StateLogEntry entry = history.get(index);
            if (entry.toState().equals(target) && !entry.skipped()) entered = true;
            if (entry.fromState() != null && entry.fromState().equals(target)) {
                if (entry.skipped()) skippedStage = true;
                else if (entered) passed = true;
            }
        }
        if (!entered || !passed || skippedStage) {
            throw new BizException(LifecycleErrors.RETURN_TARGET_INVALID);
        }
        return target;
    }

    private <D> boolean guardAllows(
            com.plant.eam.lifecycle.api.TransitionGuard<D> guard, D document) {
        if (guard == null) return true;
        GuardResult result = guard.check(document);
        return result != null && result.allowed();
    }

    private <D> String ruleReferences(StageRule<D> stageRule, Decision decision) {
        try {
            return objectMapper.writeValueAsString(
                    Map.of(
                            "ruleType", stageRule.ruleTypeCode(),
                            "versionId", decision.versionId(),
                            "matchedRowIds", decision.matchedRowIds()));
        } catch (RuntimeException exception) {
            throw new BizException(LifecycleErrors.STAGE_RULE_INVALID, "无法序列化阶段规则依据");
        }
    }

    private void requireExecutable(StateMachineDefinition<?> definition) {
        if (!definition.executable()) throw new IllegalArgumentException("状态机定义不可执行");
    }
}
