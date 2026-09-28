package com.plant.eam.lifecycle.app;

import com.plant.eam.common.CommonErrors;
import com.plant.eam.common.api.BizException;
import com.plant.eam.lifecycle.api.ActionInfo;
import com.plant.eam.lifecycle.api.StateLogApi;
import com.plant.eam.lifecycle.api.StateLogEntry;
import com.plant.eam.lifecycle.api.StateMachineDefinition;
import com.plant.eam.lifecycle.api.StateMachineRunner;
import com.plant.eam.lifecycle.api.StateTransition;
import com.plant.eam.lifecycle.domain.LifecycleErrors;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
public class LifecycleService implements StateMachineRunner, StateLogApi {

    private final JdbcTemplate jdbcTemplate;

    public LifecycleService(JdbcTemplate jdbcTemplate) {
        this.jdbcTemplate = jdbcTemplate;
    }

    @Override
    public StateTransition fire(
            StateMachineDefinition definition,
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
            StateMachineDefinition definition, String currentState, Set<String> permissions) {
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
    public void append(StateLogEntry entry) {
        jdbcTemplate.update(
                "insert into sys.lc_state_log (doc_type, doc_id, from_state, to_state, event, skipped, auto, comment, operator_id, operator_name, rule_refs, occurred_at) values (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?::jsonb, ?)",
                entry.docType(),
                entry.docId(),
                entry.fromState(),
                entry.toState(),
                entry.event(),
                entry.skipped(),
                entry.auto(),
                entry.comment(),
                entry.operatorId(),
                entry.operatorName(),
                entry.ruleRefs(),
                entry.occurredAt());
    }

    @Override
    @Transactional(readOnly = true)
    public List<StateLogEntry> forDocument(String docType, UUID docId) {
        return jdbcTemplate.query(
                "select doc_type, doc_id, from_state, to_state, event, skipped, auto, comment, operator_id, operator_name, rule_refs::text, occurred_at from sys.lc_state_log where doc_type = ? and doc_id = ? order by occurred_at, id",
                (rs, rowNum) ->
                        new StateLogEntry(
                                rs.getString("doc_type"),
                                rs.getObject("doc_id", UUID.class),
                                rs.getString("from_state"),
                                rs.getString("to_state"),
                                rs.getString("event"),
                                rs.getBoolean("skipped"),
                                rs.getBoolean("auto"),
                                rs.getString("comment"),
                                rs.getObject("operator_id", UUID.class),
                                rs.getString("operator_name"),
                                rs.getString("rule_refs"),
                                rs.getObject("occurred_at", java.time.OffsetDateTime.class)),
                docType,
                docId);
    }
}
