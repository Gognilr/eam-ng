package com.plant.eam.approval.app;

import com.plant.eam.approval.api.*;
import com.plant.eam.common.CommonErrors;
import com.plant.eam.common.Ids;
import com.plant.eam.common.api.BizException;
import com.plant.eam.common.security.NoDataScope;
import java.time.OffsetDateTime;
import java.util.*;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.*;
import org.springframework.transaction.support.*;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

/** Q-583：approval拥有的真实完成写入/证明，不由消费方自报结果建立证明。 */
@Service
@Transactional(propagation = Propagation.MANDATORY)
@NoDataScope(reason = "Q-583内部最小完成事实核验，只固定匹配事件/实例/终态；无HTTP和档案查询，不授予业务写权限")
public class ApprovalCompletionProofService implements ApprovalCompletionProofApi {
    private final JdbcTemplate jdbc;
    private final ObjectMapper mapper;
    private final Ids ids;
    private final ApplicationEventPublisher events;

    public ApprovalCompletionProofService(
            JdbcTemplate jdbc, ObjectMapper mapper, Ids ids, ApplicationEventPublisher events) {
        this.jdbc = jdbc;
        this.mapper = mapper;
        this.ids = ids;
        this.events = events;
    }

    /** 仅本模块真实结束命令调用，先写完成事实再发布原事件，不回填历史。 */
    public void publish(ApprovalCompleted event) {
        writable();
        var instance =
                rows(
                        "select to_jsonb(i) from wf.apv_instance i where id=? for update",
                        event.instanceId());
        if (instance.size() != 1 || !matchesInstance(instance.getFirst(), event)) throw conflict();
        int inserted =
                jdbc.update(
                        """
            insert into wf.apv_completion(id,instance_id,doc_type,doc_id,gate_code,result,last_opinion,completed_at)
            values(?,?,?,?,?,?,?,?)
            """,
                        ids.newId(),
                        event.instanceId(),
                        event.docType(),
                        event.docId(),
                        event.gateCode(),
                        event.result().name(),
                        event.lastOpinion(),
                        OffsetDateTime.parse(instance.getFirst().path("ended_at").asText()));
        if (inserted != 1) throw conflict();
        var proof = prove(event).orElseThrow(this::conflict);
        proof.verify();
        events.publishEvent(event);
        proof.verify();
    }

    @Override
    public Optional<Proof> prove(ApprovalCompleted event) {
        writable();
        if (event == null
                || event.instanceId() == null
                || event.docId() == null
                || event.docType() == null
                || event.gateCode() == null
                || event.result() == null) return Optional.empty();
        // Q-583：实例共享锁与完成命令的实例写锁互斥，直至事务结束。
        // 完成事实仅可追加且实例唯一。普通读后保留完整快照复核；FOR SHARE 会要求额外 UPDATE 权限。
        var instance =
                rows(
                        "select to_jsonb(i) from wf.apv_instance i where id=? for share",
                        event.instanceId());
        var completion =
                rows(
                        "select to_jsonb(c) from wf.apv_completion c where instance_id=?",
                        event.instanceId());
        if (instance.size() != 1
                || completion.size() != 1
                || !matchesInstance(instance.getFirst(), event)
                || !matches(completion.getFirst(), event)
                || !completion
                        .getFirst()
                        .path("completed_at")
                        .equals(instance.getFirst().path("ended_at"))) return Optional.empty();
        var token = new TransactionSynchronization() {};
        TransactionSynchronizationManager.registerSynchronization(token);
        var proof = new Receipt(event, instance, completion, token);
        proof.verify();
        TransactionSynchronizationManager.registerSynchronization(
                new TransactionSynchronization() {
                    @Override
                    public void beforeCommit(boolean readOnly) {
                        if (readOnly) throw denied();
                        proof.verify();
                    }
                });
        return Optional.of(proof);
    }

    private final class Receipt implements Proof {
        private final ApprovalCompleted event;
        private final List<JsonNode> instance, completion;
        private final TransactionSynchronization token;

        private Receipt(
                ApprovalCompleted event,
                List<JsonNode> instance,
                List<JsonNode> completion,
                TransactionSynchronization token) {
            this.event = event;
            this.instance = instance;
            this.completion = completion;
            this.token = token;
        }

        @Override
        public UUID completionId() {
            return UUID.fromString(completion.getFirst().path("id").asText());
        }

        @Override
        public void verify() {
            writable();
            if (!TransactionSynchronizationManager.getSynchronizations().contains(token))
                throw denied();
            if (!instance.equals(
                            rows(
                                    "select to_jsonb(i) from wf.apv_instance i where id=?",
                                    event.instanceId()))
                    || !completion.equals(
                            rows(
                                    "select to_jsonb(c) from wf.apv_completion c where instance_id=?",
                                    event.instanceId()))) throw conflict();
        }
    }

    private boolean matchesInstance(JsonNode row, ApprovalCompleted event) {
        return event.result() != null
                && row.hasNonNull("ended_at")
                && event.result().name().equals(row.path("status").asText())
                && event.docType().equals(row.path("doc_type").asText())
                && event.docId().toString().equals(row.path("doc_id").asText())
                && event.gateCode().equals(row.path("gate_code").asText());
    }

    private boolean matches(JsonNode row, ApprovalCompleted event) {
        return event.docType().equals(row.path("doc_type").asText())
                && event.docId().toString().equals(row.path("doc_id").asText())
                && event.gateCode().equals(row.path("gate_code").asText())
                && event.result().name().equals(row.path("result").asText())
                && Objects.equals(
                        event.lastOpinion(),
                        row.hasNonNull("last_opinion") ? row.path("last_opinion").asText() : null);
    }

    private List<JsonNode> rows(String sql, UUID id) {
        // sql-ok: Q-583仅本类固定SQL，实例编号参数绑定，无外部SQL片段。
        return jdbc.query(sql, (rs, n) -> mapper.readTree(rs.getString(1)), id);
    }

    private void writable() {
        if (!TransactionSynchronizationManager.isActualTransactionActive()
                || !TransactionSynchronizationManager.isSynchronizationActive()
                || TransactionSynchronizationManager.isCurrentTransactionReadOnly()) throw denied();
    }

    private BizException denied() {
        return new BizException(CommonErrors.ACCESS_DENIED);
    }

    private BizException conflict() {
        return new BizException(CommonErrors.VERSION_CONFLICT);
    }
}
