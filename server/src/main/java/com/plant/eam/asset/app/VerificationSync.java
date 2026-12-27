package com.plant.eam.asset.app;

import static com.plant.eam.asset.app.VerificationCommandService.*;
import static com.plant.eam.asset.app.VerificationSourceStore.*;

import com.plant.eam.audit.api.*;
import com.plant.eam.common.*;
import com.plant.eam.common.api.BizException;
import com.plant.eam.common.module.*;
import com.plant.eam.common.module.SyncOperationHandler.*;
import com.plant.eam.file.api.*;
import com.plant.eam.iam.api.CurrentUserApi;
import java.time.Clock;
import java.time.OffsetDateTime;
import java.time.temporal.ChronoUnit;
import java.util.*;
import org.springframework.stereotype.Component;
import org.springframework.transaction.support.*;

/** P4 负责当前连接、时间窗、操作号、摘要和最终回执。只处理两种明确的在线意图。 */
@Component
class VerificationSync {
    private final VerificationSourceStore sources;
    private final VerificationStore records;
    private final VerificationAccess access;
    private final VerificationIdentity identity;
    private final VerificationOwner owner;
    private final VerificationCommandService commands;
    private final FileBusinessReferenceApi files;
    private final VerificationPhotoApi photos;
    private final CurrentUserApi users;
    private final AuditApi audit;
    private final Ids ids;
    private final Clock clock;

    VerificationSync(
            VerificationSourceStore sources,
            VerificationStore records,
            VerificationAccess access,
            VerificationIdentity identity,
            VerificationOwner owner,
            VerificationCommandService commands,
            FileBusinessReferenceApi files,
            VerificationPhotoApi photos,
            CurrentUserApi users,
            AuditApi audit,
            Ids ids,
            Clock clock) {
        this.sources = sources;
        this.records = records;
        this.access = access;
        this.identity = identity;
        this.owner = owner;
        this.commands = commands;
        this.files = files;
        this.photos = photos;
        this.users = users;
        this.audit = audit;
        this.ids = ids;
        this.clock = clock;
    }

    private abstract static class Handler implements SyncOperationHandler {
        private final VerificationSync service;
        private final boolean draft;

        Handler(VerificationSync service, boolean draft) {
            this.service = service;
            this.draft = draft;
        }

        public String moduleCode() {
            return "asset";
        }

        public String operationCode() {
            return draft ? "asset.verify.confirm" : "asset.verify.submit";
        }

        public Set<String> allowedDeviceKinds() {
            return VerificationIdentity.KINDS;
        }

        public ScopeDecision validateScope(SyncExecutionContext context, Operation operation) {
            try {
                service.check(context, operation, draft);
                return new ScopeDecision(true, null, null);
            } catch (BizException failure) {
                return new ScopeDecision(false, failure.code(), failure.getMessage());
            }
        }

        public Decision apply(
                SyncExecutionContext context, Operation operation, boolean timeSuspect) {
            if (timeSuspect)
                return new Decision(
                        Decision.Status.REJECTED, CommonErrors.VALIDATION_FAILED.code(), "请核对终端时间");
            return service.accept(context, operation, draft);
        }
    }

    @Component
    static final class Confirm extends Handler {
        Confirm(VerificationSync service) {
            super(service, true);
        }
    }

    @Component
    static final class Submit extends Handler {
        Submit(VerificationSync service) {
            super(service, false);
        }

        @Override
        public Set<UUID> prerequisiteOperationIds(Operation op) {
            // check 已比对原件中的确认号，P4 另核同人同端的成功回执。
            return op.payload().has("draftId")
                    ? Set.of(UUID.fromString(op.payload().get("confirmationId").asString()))
                    : Set.of();
        }
    }

    private record Checked(
            VerificationIdentity.Actor actor, VerificationPayload data, Source prior) {}

    private Checked check(SyncExecutionContext context, Operation op, boolean draft) {
        var actor = identity.mobile(context);
        var data = VerificationPayload.parse(op, draft, actor.owner(), clock);
        var prior = sources.find(null, op.entityId()).orElse(null);
        if (prior != null) {
            if (!prior.owns(actor) || !owner.visible(actor.id(), prior) || !owner.intact(prior))
                throw missing();
            if (prior.submitted()) {
                var record = records.get(prior.id(), false);
                if (!prior.matches(record)) throw missing();
            }
        }
        if (data.draftId() != null) {
            if (prior == null
                    || prior.localOp() == null
                    || !prior.id().equals(data.draftId())
                    || !prior.origin().input().opId().equals(data.confirmation())) throw missing();
        } else if (!access.readable(actor.id(), data.input(), null)) throw missing();
        return new Checked(actor, data, prior);
    }

    private Decision accept(SyncExecutionContext context, Operation op, boolean draft) {
        Source source;
        // 预检失败只留 P4 拒绝回执。首次写入之后不捕获异常，交整笔事务回滚。
        try {
            var initial = check(context, op, draft);
            sources.lock(op.entityId(), initial.data().local());
            var checked = check(context, op, draft);
            var data = checked.data();
            var actor = checked.actor();
            if (sources.used(data.local(), op.opId())) throw conflict();
            if (data.draftId() != null) {
                source = checked.prior();
                if (source.submitted()
                        || source.version() != data.version()
                        || op.opId().equals(source.localOp())
                        || op.deviceTime()
                                .isBefore(OffsetDateTime.parse(source.origin().confirmedAt()))
                        || source.origin().digests().containsKey(op.opId())
                        || !source.origin()
                                .evidence()
                                .equals(access.capture(source.origin().input(), true)))
                    throw conflict();
            } else {
                if (checked.prior() != null) throw conflict();
                var frozen = access.capture(data.input(), true);
                requireDifference(data.input(), frozen);
                var digests = new TreeMap<UUID, String>();
                for (var photo : data.photos()) digests.put(photo.fileId(), photo.sha256());
                for (var entry : digests.entrySet())
                    if (!photos.temporary(entry.getKey(), entry.getValue())) throw missing();
                var origin =
                        new Origin(
                                data.input(),
                                frozen,
                                data.filledAt(),
                                op.deviceTime().toString(),
                                data.photos());
                source =
                        new Source(
                                ids.newId(),
                                op.entityId(),
                                actor.id(),
                                actor.device(),
                                data.local(),
                                origin,
                                clock.instant().truncatedTo(ChronoUnit.MICROS),
                                0,
                                null);
            }
        } catch (BizException failure) {
            return new Decision(Decision.Status.REJECTED, failure.code(), failure.getMessage());
        }
        if (op.opId().equals(source.origin().input().opId())) {
            sources.save(source);
            owner.bind(source, files);
        }
        if (!owner.intact(source)) throw missing();
        if (draft) {
            audit.log(
                    new AuditCommand(
                            "BUSINESS",
                            "verify.confirm",
                            "asset",
                            owner.docType(),
                            source.id(),
                            source.actor(),
                            users.current().username(),
                            "现场核对草稿",
                            Map.of("status", "DRAFT", "photos", source.origin().photos().size())));
        } else {
            var original = source.origin().input();
            var request =
                    new Submission(
                            op.opId(),
                            original.target(),
                            original.result(),
                            original.proposed(),
                            original.verifiedAt());
            var submitted = commands.submit(request, source.id(), source.origin().evidence());
            sources.link(source, submitted.receivedAt());
        }
        TransactionSynchronizationManager.registerSynchronization(
                new TransactionSynchronization() {
                    @Override
                    public void beforeCommit(boolean readOnly) {
                        var finalSource =
                                sources.find(source.id(), null)
                                        .orElseThrow(VerificationCommandService::missing);
                        if (readOnly
                                || !finalSource.owns(identity.mobile(context))
                                || !owner.visible(source.actor(), finalSource)
                                || !source.origin().equals(finalSource.origin())
                                || !owner.intact(finalSource)
                                || !source.origin()
                                        .evidence()
                                        .equals(access.capture(source.origin().input(), false)))
                            throw missing();
                        if (draft
                                ? !source.equals(finalSource)
                                : !finalSource.matches(records.get(source.id(), false)))
                            throw conflict();
                    }
                });
        return new Decision(Decision.Status.APPLIED, null, null);
    }
}
