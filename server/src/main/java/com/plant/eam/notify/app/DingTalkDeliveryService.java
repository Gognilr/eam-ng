package com.plant.eam.notify.app;

import com.plant.eam.common.Ids;
import com.plant.eam.iam.api.UserQueryApi;
import com.plant.eam.integration.api.IntegrationDeliveryResult;
import com.plant.eam.integration.api.IntegrationEnqueueCommand;
import com.plant.eam.integration.api.IntegrationExecutionContext;
import com.plant.eam.integration.api.IntegrationGateway;
import com.plant.eam.integration.api.IntegrationMessage;
import com.plant.eam.notify.domain.DingTalkBeforeSendException;
import com.plant.eam.notify.domain.DingTalkResultPolicy;
import com.plant.eam.notify.spi.DingTalkGateway;
import java.time.Clock;
import java.time.OffsetDateTime;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

/** 规格：P4 1.5/Q-168；外部受理、结果查询与通知送达分别持久化。 */
@Service
public class DingTalkDeliveryService {
    public static final String SEND = "notify.dingtalk.send";
    public static final String POLL = "notify.dingtalk.poll";
    private final JdbcTemplate jdbc;
    private final Ids ids;
    private final Clock clock;
    private final ObjectMapper mapper;
    private final ObjectProvider<IntegrationGateway> outbox;
    private final UserQueryApi users;
    private final DingTalkGateway gateway;
    private final DingTalkParameters parameters;
    private final DingTalkResultPolicy results;
    private final TransactionTemplate independent;

    public DingTalkDeliveryService(
            JdbcTemplate jdbc,
            Ids ids,
            Clock clock,
            ObjectMapper mapper,
            ObjectProvider<IntegrationGateway> outbox,
            UserQueryApi users,
            DingTalkGateway gateway,
            DingTalkParameters parameters,
            DingTalkResultPolicy results,
            PlatformTransactionManager transactionManager) {
        this.jdbc = jdbc;
        this.ids = ids;
        this.clock = clock;
        this.mapper = mapper;
        this.outbox = outbox;
        this.users = users;
        this.gateway = gateway;
        this.parameters = parameters;
        this.results = results;
        independent = new TransactionTemplate(transactionManager);
        independent.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);
    }

    @Transactional
    public void enqueueDue(boolean digest) {
        OffsetDateTime now = now();
        List<Pending> pending =
                jdbc.query(
                        "select d.id, m.recipient_id, m.masked_body from sys.ntf_delivery d join sys.ntf_message m on m.id = d.message_id left join sys.ntf_rule r on r.id = m.rule_id where d.channel = 'DINGTALK' and d.status in ('PENDING','DEFERRED') and d.dingtalk_task_id is null and d.scheduled_at <= ? and (coalesce(r.frequency, 'ONCE') = 'DAILY_DIGEST') = ? order by m.recipient_id, d.scheduled_at, d.created_at limit 1000 for update of d skip locked",
                        (rs, row) ->
                                new Pending(
                                        rs.getObject("id", UUID.class),
                                        rs.getObject("recipient_id", UUID.class),
                                        rs.getString("masked_body")),
                        now,
                        digest);
        Map<UUID, List<Pending>> batches = new LinkedHashMap<>();
        for (Pending row : pending) {
            if (row.maskedText() == null || row.maskedText().isBlank()) {
                jdbc.update(
                        "update sys.ntf_delivery set status = 'FAILED', error = '缺少脱敏文本快照', updated_at = ?, version = version + 1 where id = ?",
                        now,
                        row.id());
                continue;
            }
            batches.computeIfAbsent(
                            digest ? row.recipientId() : row.id(),
                            ignored -> new java.util.ArrayList<>())
                    .add(row);
        }
        for (List<Pending> rows : batches.values()) {
            UUID taskId = ids.newId();
            String text =
                    rows.stream()
                            .map(Pending::maskedText)
                            .collect(java.util.stream.Collectors.joining("\n"));
            jdbc.update(
                    "insert into sys.ntf_dingtalk_task (id, created_at, updated_at, version, recipient_id, masked_text, state) values (?, ?, ?, 0, ?, ?, 'READY')",
                    taskId,
                    now,
                    now,
                    rows.getFirst().recipientId(),
                    text);
            UUID outboxId =
                    outbox.getObject()
                            .enqueue(
                                    new IntegrationEnqueueCommand(
                                            "DINGTALK",
                                            SEND,
                                            taskId.toString(),
                                            mapper.createObjectNode().put("maskedText", text),
                                            null,
                                            null));
            jdbc.update(
                    "update sys.ntf_dingtalk_task set send_outbox_id = ? where id = ?",
                    outboxId,
                    taskId);
            for (Pending row : rows)
                jdbc.update(
                        "update sys.ntf_delivery set dingtalk_task_id = ?, updated_at = ?, version = version + 1 where id = ?",
                        taskId,
                        now,
                        row.id());
        }
    }

    @Transactional
    public void enqueuePolls() {
        var settings = parameters.required();
        OffsetDateTime now = now();
        for (UUID id :
                jdbc.query(
                        "select id from sys.ntf_dingtalk_task where (state = 'REQUESTING' and updated_at < ?) or (state = 'ACCEPTED' and accepted_at <= ?) order by created_at limit 100 for update skip locked",
                        (rs, row) -> rs.getObject("id", UUID.class),
                        now.minus(settings.httpTimeout()),
                        now.minus(settings.resultTimeout()))) unknown(id, "发送结果待人工确认");
        List<Task> tasks =
                jdbc.query(
                        "select id, recipient_id, masked_text, state, target_user_id, agent_id, app_key_sha256, external_task_id, send_outbox_id, poll_outbox_id, accepted_at from sys.ntf_dingtalk_task where state = 'ACCEPTED' and next_poll_at <= ? and poll_outbox_id is null order by next_poll_at limit 100 for update skip locked",
                        DingTalkDeliveryService::row,
                        now);
        for (Task task : tasks) {
            if (!task.acceptedAt().plus(settings.resultTimeout()).isAfter(now)) {
                unknown(task.id(), "发送结果查询超时");
                continue;
            }
            UUID outboxId =
                    outbox.getObject()
                            .enqueue(
                                    new IntegrationEnqueueCommand(
                                            "DINGTALK",
                                            POLL,
                                            "poll:" + task.id(),
                                            mapper.createObjectNode(),
                                            null,
                                            null));
            jdbc.update(
                    "update sys.ntf_dingtalk_task set poll_outbox_id = ?, updated_at = ?, version = version + 1 where id = ?",
                    outboxId,
                    now,
                    task.id());
        }
    }

    public IntegrationDeliveryResult send(
            IntegrationExecutionContext context, IntegrationMessage message) {
        if (!context.enabled()) return outcome(false, "集成已关闭");
        Task task = load(UUID.fromString(message.businessKey()));
        if (!message.id().equals(task.sendOutboxId())
                || message.docId() != null
                || message.docType() != null
                || message.payload().size() != 1
                || !message.payload().path("maskedText").isString()
                || !task.maskedText().equals(message.payload().path("maskedText").asString()))
            return outcome(false, "脱敏载荷校验失败");
        if (!"READY".equals(task.state())) return outcome(!"UNKNOWN".equals(task.state()), "任务已登记");
        Integer remaining =
                jdbc.queryForObject(
                        "select count(*) from sys.ntf_delivery where dingtalk_task_id = ? and status in ('PENDING','DEFERRED')",
                        Integer.class,
                        task.id());
        if (remaining == null || remaining == 0) {
            independent.executeWithoutResult(
                    status -> finish(task.id(), "FAILED", "SKIPPED", "关联提醒已处理"));
            return outcome(true, "关联提醒已处理");
        }
        var settings = parameters.required();
        long agentId = positiveAgent(context.parameters());
        String identity = appIdentity(context.secrets());
        String target = users.activeDingtalkUserId(task.recipientId()).orElse(null);
        if (target == null) {
            independent.executeWithoutResult(
                    status -> finish(task.id(), "FAILED", "SKIPPED", "接收账号未绑定或已停用"));
            return outcome(true, "接收账号未绑定或已停用");
        }
        if (target.contains(",") || target.chars().anyMatch(Character::isISOControl))
            return outcome(false, "接收账号映射格式无效");
        boolean claimed =
                Boolean.TRUE.equals(
                        independent.execute(
                                status ->
                                        jdbc.update(
                                                        "update sys.ntf_dingtalk_task set state = 'REQUESTING', target_user_id = ?, agent_id = ?, app_key_sha256 = ?, updated_at = ?, version = version + 1 where id = ? and state = 'READY'",
                                                        target,
                                                        agentId,
                                                        identity,
                                                        now(),
                                                        task.id())
                                                == 1));
        if (!claimed) return outcome(true, "任务已登记");
        try {
            JsonNode response =
                    gateway.send(
                            context.secrets(),
                            agentId,
                            target,
                            task.maskedText(),
                            settings.httpTimeout());
            if (DingTalkResultPolicy.ok(response)
                    && response.path("task_id").isIntegralNumber()
                    && response.path("task_id").canConvertToLong()
                    && response.path("task_id").longValue() > 0) {
                independent.executeWithoutResult(
                        status ->
                                jdbc.update(
                                        "update sys.ntf_dingtalk_task set state = 'ACCEPTED', external_task_id = ?, accepted_at = ?, next_poll_at = ?, error = null, updated_at = ?, version = version + 1 where id = ? and state in ('REQUESTING','UNKNOWN')",
                                        response.path("task_id").longValue(),
                                        now(),
                                        now().plus(settings.pollInterval()),
                                        now(),
                                        task.id()));
                return outcome(true, "异步任务已受理");
            }
            if (response != null
                    && response.path("errcode").isIntegralNumber()
                    && response.path("errcode").longValue() != 0) {
                independent.executeWithoutResult(
                        status -> finish(task.id(), "FAILED", "FAILED", "钉钉拒绝发送"));
                return outcome(false, "钉钉拒绝发送");
            }
        } catch (DingTalkBeforeSendException exception) {
            independent.executeWithoutResult(
                    status ->
                            jdbc.update(
                                    "update sys.ntf_dingtalk_task set state = 'READY', error = '钉钉认证失败，未执行发送', updated_at = ?, version = version + 1 where id = ? and state = 'REQUESTING'",
                                    now(),
                                    task.id()));
            return outcome(false, "钉钉认证失败，未执行发送");
        } catch (RuntimeException exception) {
            // 不保留异常原文：HTTP 异常可能含 URL 令牌或响应中的个人信息。
        }
        independent.executeWithoutResult(status -> unknown(task.id(), "发送结果待人工确认"));
        return outcome(false, "发送结果待人工确认");
    }

    public IntegrationDeliveryResult poll(
            IntegrationExecutionContext context, IntegrationMessage message) {
        if (!context.enabled()) return outcome(false, "集成已关闭");
        if (!message.businessKey().startsWith("poll:")
                || message.payload().size() != 0
                || message.docId() != null
                || message.docType() != null) return outcome(false, "查询载荷校验失败");
        Task task = load(UUID.fromString(message.businessKey().substring(5)));
        if (!message.id().equals(task.pollOutboxId())) return outcome(false, "查询任务关联不匹配");
        if (!"ACCEPTED".equals(task.state())) return outcome(true, "查询任务已结束");
        if (!task.appKeySha256().equals(appIdentity(context.secrets())))
            return outcome(false, "钉钉应用配置已变更");
        var settings = parameters.required();
        if (!task.acceptedAt().plus(settings.resultTimeout()).isAfter(now())) {
            independent.executeWithoutResult(status -> unknown(task.id(), "发送结果查询超时"));
            return outcome(true, "发送结果查询超时");
        }
        try {
            JsonNode progress =
                    gateway.progress(
                            context.secrets(),
                            task.agentId(),
                            task.externalTaskId(),
                            settings.httpTimeout());
            if (!DingTalkResultPolicy.ok(progress)) return outcome(false, "钉钉结果查询失败");
            JsonNode result =
                    DingTalkResultPolicy.completed(progress)
                            ? gateway.result(
                                    context.secrets(),
                                    task.agentId(),
                                    task.externalTaskId(),
                                    settings.httpTimeout())
                            : null;
            if (result != null && !DingTalkResultPolicy.ok(result))
                return outcome(false, "钉钉结果查询失败");
            DingTalkResultPolicy.Outcome state =
                    results.evaluate(progress, result, task.targetUserId());
            independent.executeWithoutResult(
                    status -> {
                        if (state == DingTalkResultPolicy.Outcome.SENT)
                            finish(task.id(), "SUCCEEDED", "SENT", null);
                        else if (state == DingTalkResultPolicy.Outcome.FAILED)
                            finish(task.id(), "FAILED", "FAILED", "钉钉目标用户发送失败");
                        else
                            jdbc.update(
                                    "update sys.ntf_dingtalk_task set poll_outbox_id = null, next_poll_at = ?, updated_at = ?, version = version + 1 where id = ? and state = 'ACCEPTED'",
                                    now().plus(settings.pollInterval()),
                                    now(),
                                    task.id());
                    });
            return outcome(
                    true, state == DingTalkResultPolicy.Outcome.PENDING ? "发送结果待确认" : "发送结果已确认");
        } catch (RuntimeException exception) {
            return outcome(false, "钉钉结果查询失败");
        }
    }

    private void finish(UUID id, String taskState, String deliveryState, String error) {
        OffsetDateTime now = now();
        jdbc.update(
                "update sys.ntf_dingtalk_task set state = ?, error = ?, updated_at = ?, version = version + 1 where id = ?",
                taskState,
                error,
                now,
                id);
        jdbc.update(
                "update sys.ntf_delivery set status = ?, sent_at = ?, attempts = attempts + 1, error = ?, updated_at = ?, version = version + 1 where dingtalk_task_id = ? and status in ('PENDING','DEFERRED')",
                deliveryState,
                "SENT".equals(deliveryState) ? now : null,
                error,
                now,
                id);
    }

    private void unknown(UUID id, String error) {
        jdbc.update(
                "update sys.ntf_dingtalk_task set state = 'UNKNOWN', error = ?, updated_at = ?, version = version + 1 where id = ? and state in ('REQUESTING','ACCEPTED')",
                error,
                now(),
                id);
        jdbc.update(
                "update sys.ntf_delivery set error = ?, updated_at = ?, version = version + 1 where dingtalk_task_id = ? and status in ('PENDING','DEFERRED')",
                error,
                now(),
                id);
    }

    private Task load(UUID id) {
        return jdbc.queryForObject(
                "select id, recipient_id, masked_text, state, target_user_id, agent_id, app_key_sha256, external_task_id, send_outbox_id, poll_outbox_id, accepted_at from sys.ntf_dingtalk_task where id = ?",
                DingTalkDeliveryService::row,
                id);
    }

    private static Task row(java.sql.ResultSet rs, int index) throws java.sql.SQLException {
        return new Task(
                rs.getObject("id", UUID.class),
                rs.getObject("recipient_id", UUID.class),
                rs.getString("masked_text"),
                rs.getString("state"),
                rs.getString("target_user_id"),
                (Long) rs.getObject("agent_id"),
                rs.getString("app_key_sha256"),
                (Long) rs.getObject("external_task_id"),
                rs.getObject("send_outbox_id", UUID.class),
                rs.getObject("poll_outbox_id", UUID.class),
                rs.getObject("accepted_at", OffsetDateTime.class));
    }

    private IntegrationDeliveryResult outcome(boolean success, String state) {
        return new IntegrationDeliveryResult(
                success, null, mapper.createObjectNode().put("state", state), null);
    }

    private OffsetDateTime now() {
        return OffsetDateTime.now(clock);
    }

    private static long positiveAgent(JsonNode parameters) {
        JsonNode agent = parameters == null ? null : parameters.path("agentId");
        if (agent == null
                || !agent.isIntegralNumber()
                || !agent.canConvertToLong()
                || agent.longValue() <= 0) throw new IllegalArgumentException("钉钉应用配置不完整");
        return agent.longValue();
    }

    private static String appIdentity(JsonNode secrets) {
        if (secrets == null
                || !secrets.path("appKey").isString()
                || secrets.path("appKey").asString().isBlank())
            throw new IllegalArgumentException("钉钉应用配置不完整");
        try {
            return java.util.HexFormat.of()
                    .formatHex(
                            java.security.MessageDigest.getInstance("SHA-256")
                                    .digest(
                                            secrets.path("appKey")
                                                    .asString()
                                                    .getBytes(
                                                            java.nio.charset.StandardCharsets
                                                                    .UTF_8)));
        } catch (java.security.NoSuchAlgorithmException exception) {
            throw new IllegalStateException("钉钉应用校验不可用");
        }
    }

    private record Pending(UUID id, UUID recipientId, String maskedText) {}

    private record Task(
            UUID id,
            UUID recipientId,
            String maskedText,
            String state,
            String targetUserId,
            Long agentId,
            String appKeySha256,
            Long externalTaskId,
            UUID sendOutboxId,
            UUID pollOutboxId,
            OffsetDateTime acceptedAt) {}
}
