package com.plant.eam.lifecycle.scenario;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.plant.eam.common.api.BizException;
import com.plant.eam.lifecycle.api.ActionInfo;
import com.plant.eam.lifecycle.api.GuardResult;
import com.plant.eam.lifecycle.api.StageRule;
import com.plant.eam.lifecycle.api.StateDefinition;
import com.plant.eam.lifecycle.api.StateLogApi;
import com.plant.eam.lifecycle.api.StateLogEntry;
import com.plant.eam.lifecycle.api.StateMachineDefinition;
import com.plant.eam.lifecycle.api.StateTransitionDefinition;
import com.plant.eam.lifecycle.api.TerminalKind;
import com.plant.eam.lifecycle.api.TransitionContext;
import com.plant.eam.lifecycle.api.TransitionExecutionResult;
import com.plant.eam.lifecycle.api.TransitionGuard;
import com.plant.eam.lifecycle.api.TransitionReturn;
import com.plant.eam.lifecycle.app.LifecycleService;
import com.plant.eam.lifecycle.domain.LifecycleErrors;
import com.plant.eam.rule.api.Decision;
import com.plant.eam.rule.api.Facts;
import com.plant.eam.rule.api.RuleEngine;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.context.ApplicationEventPublisher;
import tools.jackson.databind.ObjectMapper;

class AC_LC_001_StateMachineScenarioTest {

    private static final UUID DOC_ID = UUID.fromString("0199d000-0000-7000-8000-000000000001");
    private static final UUID RULE_VERSION =
            UUID.fromString("0199d000-0000-7000-8000-000000000002");
    private static final UUID RULE_ROW = UUID.fromString("0199d000-0000-7000-8000-000000000003");

    private StateLogApi stateLogApi;
    private RuleEngine ruleEngine;
    private ApplicationEventPublisher eventPublisher;
    private LifecycleService lifecycleService;

    @BeforeEach
    void setUp() {
        stateLogApi = mock(StateLogApi.class);
        ruleEngine = mock(RuleEngine.class);
        eventPublisher = mock(ApplicationEventPublisher.class);
        lifecycleService =
                new LifecycleService(
                        stateLogApi,
                        ruleEngine,
                        eventPublisher,
                        Clock.fixed(Instant.parse("2026-09-29T00:00:00Z"), ZoneOffset.UTC),
                        new ObjectMapper());
    }

    @Test
    @DisplayName("AC-LC-001 阶段规则关闭评估后自动跳过并记录规则版本")
    void disabledStageIsSkippedAndRuleReferenceIsLogged() {
        when(ruleEngine.evaluate(eq("WO_STAGE"), eq(RULE_VERSION), any(Facts.class)))
                .thenReturn(
                        new Decision(
                                RULE_VERSION,
                                List.of(RULE_ROW),
                                Map.of("EVALUATION", false),
                                Map.of()));
        StateMachineDefinition<LifecycleDocument> definition = stagedDefinition();

        TransitionExecutionResult<LifecycleDocument> result =
                lifecycleService.fire(
                        definition,
                        new LifecycleDocument(DOC_ID, "DRAFT"),
                        "SUBMIT",
                        null,
                        context(Set.of("wo:submit"), Map.of("WO_STAGE", RULE_VERSION), null));

        assertThat(result.document().status()).isEqualTo("PENDING_APPROVAL");
        assertThat(result.transitions()).hasSize(2);
        assertThat(result.transitions().get(1).skipped()).isTrue();
        assertThat(result.transitions().get(1).auto()).isTrue();
        assertThat(result.transitions().get(1).ruleRefs())
                .contains(RULE_VERSION.toString(), RULE_ROW.toString());
        verify(stateLogApi, times(2)).append(any(StateLogEntry.class));
    }

    @Test
    @DisplayName("AC-LC-002 退回只能选择已经过且未跳过的阶段并填写原因")
    void returnRequiresCommentAndPreviouslyVisitedNonSkippedStage() {
        StateMachineDefinition<LifecycleDocument> definition = returnDefinition();
        when(stateLogApi.forDocument("WO", DOC_ID))
                .thenReturn(
                        List.of(
                                log("DRAFT", "TERRITORY", false),
                                log("TERRITORY", "EVALUATION", false),
                                log("EVALUATION", "APPROVAL", true)));

        assertThatThrownBy(
                        () ->
                                lifecycleService.fire(
                                        definition,
                                        new LifecycleDocument(DOC_ID, "APPROVAL"),
                                        "RETURN",
                                        new TransitionReturn("EVALUATION"),
                                        context(Set.of("wo:return"), Map.of(), "请补充资料")))
                .isInstanceOfSatisfying(
                        BizException.class,
                        exception ->
                                assertThat(exception.code())
                                        .isEqualTo(LifecycleErrors.RETURN_TARGET_INVALID.code()));

        assertThatThrownBy(
                        () ->
                                lifecycleService.fire(
                                        definition,
                                        new LifecycleDocument(DOC_ID, "APPROVAL"),
                                        "RETURN",
                                        new TransitionReturn("TERRITORY"),
                                        context(Set.of("wo:return"), Map.of(), " ")))
                .isInstanceOfSatisfying(
                        BizException.class,
                        exception ->
                                assertThat(exception.code())
                                        .isEqualTo(LifecycleErrors.COMMENT_REQUIRED.code()));

        TransitionExecutionResult<LifecycleDocument> result =
                lifecycleService.fire(
                        definition,
                        new LifecycleDocument(DOC_ID, "APPROVAL"),
                        "RETURN",
                        new TransitionReturn("TERRITORY"),
                        context(Set.of("wo:return"), Map.of(), "请补充资料"));

        assertThat(result.document().status()).isEqualTo("TERRITORY");
    }

    @Test
    @DisplayName("AC-LC-003 可用动作按当前状态、权限和轻量守卫过滤")
    void availableActionsUseStatePermissionAndLightGuard() {
        TransitionGuard<LifecycleDocument> lightGuard = document -> GuardResult.allow();
        TransitionGuard<LifecycleDocument> completeGuard =
                document -> GuardResult.reject("关联的作业许可尚未签发");
        StateMachineDefinition<LifecycleDocument> definition =
                StateMachineDefinition.<LifecycleDocument>builder(
                                "WO",
                                LifecycleDocument::status,
                                LifecycleDocument::withStatus,
                                LifecycleDocument::id,
                                document -> document.id().toString())
                        .state(StateDefinition.of("DRAFT", "草稿"))
                        .state(StateDefinition.of("PENDING", "待办"))
                        .transition(
                                StateTransitionDefinition.<LifecycleDocument>builder(
                                                "DRAFT", "SUBMIT", "PENDING", "submit", "提交")
                                        .permission("wo:submit")
                                        .guards(lightGuard, completeGuard)
                                        .build())
                        .transition(
                                StateTransitionDefinition.<LifecycleDocument>builder(
                                                "DRAFT", "CANCEL", "CANCELLED", "cancel", "取消")
                                        .permission("wo:cancel")
                                        .build())
                        .state(StateDefinition.terminal("CANCELLED", "已取消", TerminalKind.ABORTED))
                        .build();
        List<ActionInfo> actions =
                lifecycleService.availableActions(
                        definition,
                        new LifecycleDocument(DOC_ID, "DRAFT"),
                        context(Set.of("wo:submit"), Map.of(), null));

        assertThat(actions).extracting(ActionInfo::code).containsExactly("submit");
        assertThatThrownBy(
                        () ->
                                lifecycleService.fire(
                                        definition,
                                        new LifecycleDocument(DOC_ID, "DRAFT"),
                                        "SUBMIT",
                                        null,
                                        context(Set.of("wo:submit"), Map.of(), null)))
                .isInstanceOfSatisfying(
                        BizException.class,
                        exception ->
                                assertThat(exception.code())
                                        .isEqualTo(LifecycleErrors.GUARD_REJECTED.code()));
    }

    private StateMachineDefinition<LifecycleDocument> stagedDefinition() {
        return StateMachineDefinition.<LifecycleDocument>builder(
                        "WO",
                        LifecycleDocument::status,
                        LifecycleDocument::withStatus,
                        LifecycleDocument::id,
                        document -> document.id().toString())
                .state(StateDefinition.of("DRAFT", "草稿"))
                .state(
                        StateDefinition.staged(
                                "EVALUATION",
                                "评估",
                                new StageRule<>(
                                        "EVALUATION",
                                        "WO_STAGE",
                                        "EVALUATION",
                                        document -> new Facts(Map.of()))))
                .state(StateDefinition.of("PENDING_APPROVAL", "待审批"))
                .transition(
                        StateTransitionDefinition.<LifecycleDocument>builder(
                                        "DRAFT", "SUBMIT", "EVALUATION", "submit", "提交")
                                .permission("wo:submit")
                                .build())
                .transition(
                        StateTransitionDefinition.<LifecycleDocument>builder(
                                        "EVALUATION", "PASS", "PENDING_APPROVAL", "pass", "通过")
                                .stagePass()
                                .build())
                .build();
    }

    private StateMachineDefinition<LifecycleDocument> returnDefinition() {
        return StateMachineDefinition.<LifecycleDocument>builder(
                        "WO",
                        LifecycleDocument::status,
                        LifecycleDocument::withStatus,
                        LifecycleDocument::id,
                        document -> document.id().toString())
                .state(StateDefinition.of("DRAFT", "草稿"))
                .state(StateDefinition.stage("TERRITORY", "属地确认", "TERRITORY"))
                .state(StateDefinition.stage("EVALUATION", "评估", "EVALUATION"))
                .state(StateDefinition.of("APPROVAL", "审批"))
                .transition(
                        StateTransitionDefinition.<LifecycleDocument>builder(
                                        "APPROVAL", "RETURN", null, "return", "退回")
                                .permission("wo:return")
                                .requiresComment()
                                .returnToPreviousStage()
                                .build())
                .build();
    }

    private TransitionContext context(
            Set<String> permissions, Map<String, UUID> versions, String comment) {
        return new TransitionContext(
                DOC_ID,
                permissions,
                UUID.fromString("0199d000-0000-7000-8000-000000000004"),
                "scenario-user",
                true,
                comment,
                versions);
    }

    private StateLogEntry log(String from, String to, boolean skipped) {
        return new StateLogEntry(
                "WO",
                DOC_ID,
                from,
                to,
                "PASS",
                skipped,
                skipped,
                null,
                null,
                null,
                null,
                Clock.systemUTC().instant().atOffset(ZoneOffset.UTC));
    }

    record LifecycleDocument(UUID id, String status) {
        LifecycleDocument withStatus(String nextStatus) {
            return new LifecycleDocument(id, nextStatus);
        }
    }
}
