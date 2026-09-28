package com.plant.eam.lifecycle.scenario;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.plant.eam.lifecycle.api.DocLink;
import com.plant.eam.lifecycle.api.DocLinkApi;
import com.plant.eam.lifecycle.api.DocRef;
import com.plant.eam.lifecycle.api.DocStateChanged;
import com.plant.eam.lifecycle.api.LinkType;
import com.plant.eam.lifecycle.api.StateDefinition;
import com.plant.eam.lifecycle.api.StateLogApi;
import com.plant.eam.lifecycle.api.StateLogEntry;
import com.plant.eam.lifecycle.api.StateMachineDefinition;
import com.plant.eam.lifecycle.api.StateTransitionDefinition;
import com.plant.eam.lifecycle.api.TerminalKind;
import com.plant.eam.lifecycle.api.TransitionContext;
import com.plant.eam.lifecycle.app.LifecycleService;
import com.plant.eam.rule.api.RuleEngine;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.context.ApplicationEventPublisher;
import tools.jackson.databind.ObjectMapper;

class AC_LC_004_GeneralDocEventScenarioTest {

    private static final UUID WORK_ORDER_ID =
            UUID.fromString("0199d000-0000-7000-8000-000000000021");
    private static final UUID HAZARD_ID = UUID.fromString("0199d000-0000-7000-8000-000000000022");

    @Test
    @DisplayName("AC-LC-004 关联工单关闭后来源单据通过通用事件自动推进")
    void linkedWorkOrderCompletionAutomaticallyAdvancesSourceDocument() {
        StateLogApi stateLogApi = mock(StateLogApi.class);
        ApplicationEventPublisher eventPublisher = mock(ApplicationEventPublisher.class);
        LifecycleService runner =
                new LifecycleService(
                        stateLogApi,
                        mock(RuleEngine.class),
                        eventPublisher,
                        Clock.fixed(Instant.parse("2026-09-29T00:00:00Z"), ZoneOffset.UTC),
                        new ObjectMapper());
        DocLinkApi docLinkApi = mock(DocLinkApi.class);

        DocRef hazardRef = new DocRef("HAZARD", HAZARD_ID, "HZ-TEST");
        DocLink link =
                new DocLink(
                        UUID.fromString("0199d000-0000-7000-8000-000000000023"),
                        hazardRef,
                        new DocRef("WO", WORK_ORDER_ID, "WO-TEST"),
                        LinkType.RELATED,
                        Instant.parse("2026-09-29T00:00:00Z").atOffset(ZoneOffset.UTC),
                        null);
        when(docLinkApi.linksTo("WO", WORK_ORDER_ID)).thenReturn(List.of(link));

        runner.fire(
                workOrderDefinition(),
                new TestDocument(WORK_ORDER_ID, "OPEN"),
                "CLOSE",
                null,
                new TransitionContext(
                        WORK_ORDER_ID,
                        Set.of("maint:work-order:close"),
                        UUID.fromString("0199d000-0000-7000-8000-000000000024"),
                        "scenario-user",
                        true,
                        null,
                        Map.of()));

        ArgumentCaptor<DocStateChanged> eventCaptor =
                ArgumentCaptor.forClass(DocStateChanged.class);
        verify(eventPublisher).publishEvent(eventCaptor.capture());
        DocStateChanged event = eventCaptor.getValue();
        assertThat(event.docType()).isEqualTo("WO");
        assertThat(event.docId()).isEqualTo(WORK_ORDER_ID);
        assertThat(event.toState()).isEqualTo("CLOSED");
        assertThat(event.terminal()).isEqualTo(TerminalKind.COMPLETED);

        TestDocument sourceDocument = new TestDocument(HAZARD_ID, "RECTIFYING");
        TestDocument advancedSource =
                new HazardEventConsumerFixture(docLinkApi, runner)
                        .onWorkOrderStateChanged(event, sourceDocument);

        assertThat(advancedSource.status()).isEqualTo("WAITING_ACCEPTANCE");
        ArgumentCaptor<StateLogEntry> logCaptor = ArgumentCaptor.forClass(StateLogEntry.class);
        verify(stateLogApi, times(2)).append(logCaptor.capture());
        assertThat(logCaptor.getAllValues())
                .extracting(StateLogEntry::auto)
                .containsExactly(false, true);
        assertThat(logCaptor.getAllValues().get(1).fromState()).isEqualTo("RECTIFYING");
        assertThat(logCaptor.getAllValues().get(1).toState()).isEqualTo("WAITING_ACCEPTANCE");
    }

    private StateMachineDefinition<TestDocument> workOrderDefinition() {
        return StateMachineDefinition.<TestDocument>builder(
                        "WO",
                        TestDocument::status,
                        TestDocument::withStatus,
                        TestDocument::id,
                        document -> document.id().toString())
                .state(StateDefinition.of("OPEN", "进行中"))
                .state(StateDefinition.terminal("CLOSED", "已关闭", TerminalKind.COMPLETED))
                .transition(
                        StateTransitionDefinition.<TestDocument>builder(
                                        "OPEN", "CLOSE", "CLOSED", "close", "关闭")
                                .permission("maint:work-order:close")
                                .build())
                .build();
    }

    private record TestDocument(UUID id, String status) {
        TestDocument withStatus(String nextStatus) {
            return new TestDocument(id, nextStatus);
        }
    }

    /** 测试夹具模拟未来业务模块的 Spring Modulith 事件监听器。 */
    private static final class HazardEventConsumerFixture {
        private final DocLinkApi docLinkApi;
        private final LifecycleService runner;

        private HazardEventConsumerFixture(DocLinkApi docLinkApi, LifecycleService runner) {
            this.docLinkApi = docLinkApi;
            this.runner = runner;
        }

        private TestDocument onWorkOrderStateChanged(DocStateChanged event, TestDocument source) {
            if (!"WO".equals(event.docType()) || event.terminal() != TerminalKind.COMPLETED) {
                return source;
            }
            boolean linkedToSource =
                    docLinkApi.linksTo(event.docType(), event.docId()).stream()
                            .anyMatch(
                                    link ->
                                            link.from().docType().equals("HAZARD")
                                                    && link.from().docId().equals(source.id()));
            if (!linkedToSource) {
                return source;
            }
            return runner.fire(
                            hazardDefinition(),
                            source,
                            "WORK_ORDER_CLOSED",
                            null,
                            TransitionContext.automatic(source.id()))
                    .document();
        }

        private StateMachineDefinition<TestDocument> hazardDefinition() {
            return StateMachineDefinition.<TestDocument>builder(
                            "HAZARD",
                            TestDocument::status,
                            TestDocument::withStatus,
                            TestDocument::id,
                            document -> document.id().toString())
                    .state(StateDefinition.of("RECTIFYING", "整改中"))
                    .state(StateDefinition.of("WAITING_ACCEPTANCE", "待验收"))
                    .transition(
                            StateTransitionDefinition.<TestDocument>builder(
                                            "RECTIFYING",
                                            "WORK_ORDER_CLOSED",
                                            "WAITING_ACCEPTANCE",
                                            "wait-acceptance",
                                            "进入待验收")
                                    .build())
                    .build();
        }
    }
}
