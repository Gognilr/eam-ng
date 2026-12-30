package com.plant.eam.asset.app;

import static com.plant.eam.asset.api.RunEventSource.*;
import static com.plant.eam.asset.app.RunEventAccess.*;

import com.plant.eam.asset.api.*;
import com.plant.eam.asset.app.RunEventStore.Row;
import com.plant.eam.asset.domain.*;
import com.plant.eam.asset.spi.RunEventSourceProvider;
import com.plant.eam.audit.api.*;
import com.plant.eam.common.*;
import com.plant.eam.common.api.BizException;
import com.plant.eam.common.module.SyncOperationHandler.Decision;
import java.time.*;
import java.time.temporal.ChronoUnit;
import java.util.*;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.*;
import org.springframework.transaction.support.*;
import tools.jackson.databind.ObjectMapper;

/** WP-3.4：来源核验、锁内判重、事实与派生结果在同一事务内完成。 */
@Service
public class RunEventCommands {
    private static final int DOC_TYPE_LENGTH = 40;
    private static final int NOTE_LENGTH = 200;
    private static final int LAST_FOUR_DIGIT_YEAR = 9999;

    private final RunEventAccess access;
    private final RunEventStore store;
    private final RuntimeProjection projection;
    private final List<RunEventSourceProvider> sources;
    private final ApplicationEventPublisher publisher;
    private final AuditApi audit;
    private final ObjectMapper json;
    private final Clock clock;
    private final Ids ids;

    RunEventCommands(
            RunEventAccess access,
            RunEventStore store,
            RuntimeProjection projection,
            List<RunEventSourceProvider> sources,
            ApplicationEventPublisher publisher,
            AuditApi audit,
            ObjectMapper json,
            Clock clock,
            Ids ids) {
        this.access = access;
        this.store = store;
        this.projection = projection;
        this.sources = List.copyOf(sources);
        this.publisher = publisher;
        this.audit = audit;
        this.json = json;
        this.clock = clock;
        this.ids = ids;
    }

    private record Plan(
            Access locked,
            OffsetDateTime now,
            RuntimeTimeline line,
            RunEventCmd command,
            UUID key,
            String data,
            OffsetDateTime inferred,
            UUID replay,
            Runnable verify) {}

    private void web() {
        if (access.actor().deviceId() != null) throw denied();
    }

    @Transactional
    public RunEventView record(RunEventCreate input, UUID key) {
        web();
        return apply(manual(input, key, null, this::web));
    }

    @Transactional(propagation = Propagation.MANDATORY)
    public Decision mobile(
            RunEventCreate input,
            UUID operation,
            OffsetDateTime deviceTime,
            Runnable verifyTerminal) {
        Plan plan;
        try {
            if (deviceTime == null || operation == null || access.actor().deviceId() == null)
                throw denied();
            plan = manual(input, operation, deviceTime, verifyTerminal);
        } catch (BizException failure) {
            return new Decision(Decision.Status.REJECTED, failure.code(), failure.getMessage());
        }
        // 写入开始后异常交给 P4 事务处理，不把部分保存作为业务拒绝提交。
        apply(plan);
        return new Decision(Decision.Status.APPLIED, null, null);
    }

    @Transactional(propagation = Propagation.MANDATORY)
    RunEventView online(RunEventCreate input, UUID key, Runnable terminal) {
        if (key == null || access.actor().deviceId() == null) throw denied();
        // 现场补记的实际启停时刻不是采集端时钟。只有 P4 自带单独的 deviceTime。
        return apply(manual(input, key, null, terminal));
    }

    private Plan manual(
            RunEventCreate input, UUID key, OffsetDateTime deviceTime, Runnable verify) {
        if (input == null || input.equipmentId() == null) throw bad();
        verify.run();
        var locked = access.lock(input.equipmentId());
        var now = now();
        var at =
                input.occurredAt() != null
                        ? input.occurredAt()
                        : deviceTime == null ? now : deviceTime;
        var cmd =
                new RunEventCmd(
                        input.equipmentId(),
                        input.version(),
                        input.eventType(),
                        at,
                        MANUAL,
                        null,
                        null,
                        null,
                        deviceTime,
                        input.remark());
        var data =
                locked.actor().deviceId() == null
                        ? json.writeValueAsString(input)
                        : deviceTime == null
                                ? json.writeValueAsString(
                                        Map.of(
                                                "deviceId",
                                                locked.actor().deviceId(),
                                                "online",
                                                true,
                                                "input",
                                                input))
                                : json.writeValueAsString(
                                        Map.of(
                                                "deviceId",
                                                locked.actor().deviceId(),
                                                "deviceTime",
                                                deviceTime,
                                                "input",
                                                input));
        var replay = store.replay(locked.actor().userId(), key, data, false);
        return plan(
                locked,
                now,
                cmd,
                key,
                data,
                Boolean.TRUE.equals(input.confirmed()),
                input.inferredStopAt(),
                replay,
                verify);
    }

    @Transactional(propagation = Propagation.MANDATORY)
    public void fromSource(RunEventCmd cmd) {
        if (cmd == null
                || cmd.equipmentId() == null
                || cmd.source() == null
                || cmd.source() == MANUAL
                || cmd.source() == INFERRED
                || cmd.sourceDocType() == null
                || cmd.sourceDocType().isBlank()
                || cmd.sourceDocType().length() > DOC_TYPE_LENGTH
                || cmd.sourceDocId() == null
                || cmd.sourceActionId() == null) throw bad();
        var providers = sources.stream().filter(p -> p.source() == cmd.source()).toList();
        if (providers.size() != 1) throw denied();
        var user = access.actor();
        Runnable verify =
                () -> {
                    if (access.actor() != user
                            || !providers.getFirst().authorized(user.userId(), cmd)
                            || access.actor() != user) throw denied();
                };
        verify.run();
        var locked = access.lock(cmd.equipmentId());
        var data = json.writeValueAsString(cmd);
        var replay = store.sourceReplay(cmd, user.userId(), data);
        apply(plan(locked, now(), cmd, ids.newId(), data, false, null, replay, verify));
    }

    private Plan plan(
            Access locked,
            OffsetDateTime now,
            RunEventCmd cmd,
            UUID key,
            String data,
            boolean confirmed,
            OffsetDateTime inferred,
            UUID replay,
            Runnable verify) {
        verify.run();
        var line = store.timeline(cmd.equipmentId());
        if (replay == null) {
            requireVersion(cmd.version(), locked.parent().version());
            if (cmd.eventType() == null
                    || cmd.occurredAt() == null
                    || cmd.remark() != null && cmd.remark().length() > NOTE_LENGTH) throw bad();
            precise(cmd.occurredAt());
            if (inferred != null) precise(inferred);
            if (cmd.deviceTime() != null) precise(cmd.deviceTime());
            RuntimeProjection.requireAllowed(locked.parent(), cmd.eventType());
            line.requireRecordable(
                    new RuntimeTimeline.Point(cmd.eventType(), cmd.occurredAt().toInstant()),
                    now.toInstant(),
                    confirmed,
                    inferred == null ? null : inferred.toInstant());
        }
        return new Plan(locked, now, line, cmd, key, data, inferred, replay, verify);
    }

    private RunEventView apply(Plan p) {
        if (p.replay() != null) return replay(p.locked(), p.replay(), p.line(), p.verify());
        var cmd = p.command();
        var actor = p.locked().actor().userId();
        var id = ids.newId();
        var rows = new ArrayList<Row>();
        if (p.inferred() != null) {
            var stop =
                    new RunEventCmd(
                            cmd.equipmentId(),
                            cmd.version(),
                            RunEventType.STOP,
                            p.inferred(),
                            INFERRED,
                            "RUN_EVENT",
                            id,
                            null,
                            cmd.deviceTime(),
                            null);
            rows.add(store.insert(ids.newId(), stop, actor, p.now(), null, null));
        }
        rows.add(store.insert(id, cmd, actor, p.now(), p.key(), p.data()));
        return finish(p.locked(), p.line(), rows, p.now(), p.verify());
    }

    @Transactional
    public RunEventView voidEvent(UUID id, RunEventVoidParams input, UUID key) {
        web();
        if (id == null
                || input == null
                || input.equipmentId() == null
                || input.reason() == null
                || input.reason().isBlank()
                || input.reason().length() > NOTE_LENGTH) throw bad();
        var locked = access.lock(input.equipmentId());
        var actor = locked.actor().userId();
        var current = store.find(input.equipmentId(), id);
        var data = json.writeValueAsString(Map.of("id", id, "input", input));
        var replay = store.replay(actor, key, data, true);
        var before = store.timeline(input.equipmentId());
        if (replay != null) return replay(locked, replay, before, this::web);
        requireVersion(input.equipmentVersion(), locked.parent().version());
        requireVersion(input.version(), current.version());
        if (current.voided()) throw conflict();
        var now = now();
        var cancelled = store.cancel(current, input.reason(), actor, now, key, data);
        return finish(locked, before, List.of(cancelled), now, this::web);
    }

    private RunEventView replay(Access locked, UUID id, RuntimeTimeline line, Runnable verify) {
        var row = store.find(locked.parent().id(), id);
        verify.run();
        access.unchanged(locked);
        return row.view(locked.parent(), true, line.needsReview());
    }

    private RunEventView finish(
            Access locked,
            RuntimeTimeline before,
            List<Row> rows,
            OffsetDateTime now,
            Runnable verify) {
        var cause = rows.getLast();
        var id = locked.parent().id();
        var line = store.timeline(id);
        var parent = projection.update(locked, before, line, cause, now);
        var frozen = store.snapshot(id);
        Runnable recheck =
                () -> {
                    verify.run();
                    var current = access.lock(id);
                    if (current.actor() != locked.actor()) throw denied();
                    if (!current.parent().equals(parent) || !frozen.equals(store.snapshot(id)))
                        throw conflict();
                };
        for (var row : rows) {
            audit(locked, row, line.needsReview());
            publisher.publishEvent(row.event());
        }
        if (!parent.useStatus().equals(locked.parent().useStatus()))
            publisher.publishEvent(
                    new EquipmentUseStatusChanged(
                            id, locked.parent().useStatus(), parent.useStatus(), now));
        if (line.needsReview())
            publisher.publishEvent(new RunEventInconsistent(id, cause.id(), cause.version()));
        recheck.run();
        TransactionSynchronizationManager.registerSynchronization(
                new TransactionSynchronization() {
                    @Override
                    public void beforeCommit(boolean readOnly) {
                        if (readOnly) throw denied();
                        recheck.run();
                    }
                });
        return cause.view(parent, true, line.needsReview());
    }

    private void audit(Access locked, Row row, boolean review) {
        var detail = new LinkedHashMap<String, Object>();
        detail.put("eventId", row.id());
        detail.put("eventType", row.type().name());
        detail.put("source", row.source().name());
        detail.put("occurredAt", row.at());
        detail.put("needsReview", review);
        if (row.voided()) detail.put("reason", row.reason());
        if (audit.log(
                        new AuditCommand(
                                "BUSINESS",
                                row.voided() ? "asset.run-event.void" : "asset.run-event.record",
                                "asset",
                                "EQUIPMENT",
                                row.equipmentId(),
                                locked.actor().userId(),
                                locked.actor().getUsername(),
                                row.voided() ? "作废设备启停" : "登记设备启停",
                                detail))
                == null) throw new BizException(CommonErrors.INTERNAL_ERROR);
    }

    private OffsetDateTime now() {
        return OffsetDateTime.now(clock).truncatedTo(ChronoUnit.MICROS);
    }

    private static void precise(OffsetDateTime at) {
        // PostgreSQL timestamptz 的存储精度为微秒，拒绝隐式舍入后时序合并。
        if (!at.equals(at.truncatedTo(ChronoUnit.MICROS))
                || at.getYear() < 1
                || at.getYear() > LAST_FOUR_DIGIT_YEAR) throw bad();
    }

    private static void requireVersion(Integer version, int actual) {
        if (version == null || version < 0) throw bad();
        if (version != actual) throw conflict();
    }
}
