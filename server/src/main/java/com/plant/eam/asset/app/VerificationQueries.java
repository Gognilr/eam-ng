package com.plant.eam.asset.app;

import static com.plant.eam.asset.app.VerificationCommandService.*;
import static io.swagger.v3.oas.annotations.media.Schema.RequiredMode.REQUIRED;

import com.plant.eam.asset.app.VerificationSourceStore.Source;
import com.plant.eam.common.*;
import com.plant.eam.common.api.BizException;
import com.plant.eam.lifecycle.api.ActionInfo;
import io.swagger.v3.oas.annotations.media.Schema;
import java.time.*;
import java.util.*;
import java.util.regex.Pattern;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.*;

/** B01 §3.7 公开投影不序列化人员、内部号、终端、授权、文件摘要或原审批证明。 */
@Service
@Transactional(readOnly = true)
public class VerificationQueries {
    private static final int SEARCH_TEXT_LENGTH = 100;
    private static final int CHOICE_LIMIT = 20;

    public enum VerificationStatus {
        PENDING,
        CONFIRMED,
        REJECTED,
        REFERRED,
        APPLIED
    }

    public record VerificationPhoto(
            @Schema(requiredMode = REQUIRED) UUID fileId,
            @Schema(requiredMode = REQUIRED) String capturedAt) {}

    public record VerificationTargetView(
            @Schema(requiredMode = REQUIRED) Target target,
            Proposal original,
            String equipCode,
            String locationCode,
            String tagNo,
            Instant installedAt,
            String locationName,
            @Schema(requiredMode = REQUIRED) Instant asOf,
            @Schema(requiredMode = REQUIRED) List<ActionInfo> availableActions) {}

    public record VerificationModelChoice(
            @Schema(requiredMode = REQUIRED) UUID id,
            @Schema(requiredMode = REQUIRED) String modelNo,
            @Schema(requiredMode = REQUIRED) String manufacturer) {}

    public record VerificationChoices(
            @Schema(requiredMode = REQUIRED) Target target,
            @Schema(requiredMode = REQUIRED) List<VerificationModelChoice> items,
            @Schema(requiredMode = REQUIRED) boolean more) {}

    public VerificationChoices models(String content, String q) {
        if (content == null || q == null || q.length() > SEARCH_TEXT_LENGTH || q.indexOf(0) >= 0)
            throw new BizException(CommonErrors.BAD_REQUEST);
        var actor = identity.mobile(null);
        var view = target(content);
        if (view.target().equipmentId() == null) throw missing();
        var input = new Submission(null, view.target(), Result.MATCH, null, view.asOf());
        var evidence = access.capture(input, false);
        var items = access.models(actor.id(), evidence, q.strip());
        if (!actor.equals(identity.mobile(null))
                || !access.readable(actor.id(), input, evidence)
                || !evidence.equals(access.capture(input, false))
                || !items.equals(access.models(actor.id(), evidence, q.strip()))) throw conflict();
        return new VerificationChoices(
                view.target(),
                items.stream().limit(CHOICE_LIMIT).toList(),
                items.size() > CHOICE_LIMIT);
    }

    public record VerificationRecordView(
            @Schema(requiredMode = REQUIRED) UUID id,
            @Schema(requiredMode = REQUIRED) int version,
            @Schema(requiredMode = REQUIRED) Target target,
            String equipCode,
            String locationCode,
            String tagNo,
            @Schema(requiredMode = REQUIRED) Result result,
            Proposal original,
            Proposal proposed,
            Instant installedAt,
            @Schema(requiredMode = REQUIRED) Instant verifiedAt,
            @Schema(requiredMode = REQUIRED) Instant receivedAt,
            @Schema(requiredMode = REQUIRED) VerificationStatus status,
            Instant reviewedAt,
            String reviewComment,
            UUID reviewId,
            String approvalResult,
            Integer appliedVersion,
            @Schema(requiredMode = REQUIRED) List<VerificationPhoto> photos,
            @Schema(requiredMode = REQUIRED) List<ActionInfo> availableActions) {}

    public record VerificationMobileView(
            @Schema(requiredMode = REQUIRED) UUID id,
            @Schema(requiredMode = REQUIRED) UUID entityId,
            @Schema(requiredMode = REQUIRED) int version,
            @Schema(requiredMode = REQUIRED) Target target,
            @Schema(requiredMode = REQUIRED) Result result,
            Proposal original,
            Proposal proposed,
            @Schema(requiredMode = REQUIRED) String filledAt,
            @Schema(requiredMode = REQUIRED) Instant receivedAt,
            UUID confirmationId,
            Instant submittedAt,
            @Schema(
                            requiredMode = REQUIRED,
                            allowableValues = {
                                "DRAFT",
                                "PENDING",
                                "CONFIRMED",
                                "REJECTED",
                                "REFERRED",
                                "APPLIED"
                            })
                    String status,
            @Schema(requiredMode = REQUIRED) List<VerificationPhoto> photos,
            @Schema(requiredMode = REQUIRED) List<ActionInfo> availableActions) {}

    private final VerificationIdentity identity;
    private final VerificationOwner owner;
    private final VerificationAccess access;
    private final VerificationSourceStore sources;
    private final VerificationStore records;
    private final VerificationCommandService commands;
    private final Clock clock;

    public VerificationQueries(
            VerificationIdentity identity,
            VerificationOwner owner,
            VerificationAccess access,
            VerificationSourceStore sources,
            VerificationStore records,
            VerificationCommandService commands,
            Clock clock) {
        this.identity = identity;
        this.owner = owner;
        this.access = access;
        this.sources = sources;
        this.records = records;
        this.commands = commands;
        this.clock = clock;
    }

    public VerificationTargetView target(String content) {
        var actor = identity.mobile(null);
        var code = Pattern.compile(AssetScanService.CONTENT).matcher(content);
        if (!code.matches()) throw new BizException(CommonErrors.BAD_REQUEST);
        var target = sources.locate(code.group(1), code.group(2));
        var input =
                new Submission(
                        null,
                        target,
                        target.equipmentId() == null ? Result.EXTRA : Result.MATCH,
                        null,
                        clock.instant());
        if (!access.readable(actor.id(), input, null)) throw missing();
        var evidence = access.capture(input, false);
        var codes = sources.codes(target);
        var locationName = access.locationName(actor.id(), target);
        if (!actor.equals(identity.mobile(null)) || !access.readable(actor.id(), input, evidence))
            throw missing();
        if (!target.equals(sources.locate(code.group(1), code.group(2)))
                || !evidence.equals(access.capture(input, false))) throw conflict();
        return new VerificationTargetView(
                target,
                evidence.values(),
                codes.equipCode(),
                codes.locationCode(),
                evidence.tag(),
                target.installationId() == null ? null : evidence.installedAt(),
                locationName,
                input.verifiedAt(),
                List.of(new ActionInfo("confirm", "上传草稿", "确认上传草稿", false), submit()));
    }

    private ActionInfo submit() {
        return new ActionInfo("submit", "提交核对", "提交核对", false);
    }

    private List<VerificationPhoto> photos(Source source) {
        return source == null
                ? List.of()
                : source.origin().photos().stream()
                        .map(p -> new VerificationPhoto(p.fileId(), p.capturedAt()))
                        .toList();
    }

    public VerificationMobileView mine(UUID entity) {
        var actor = identity.mobile(null);
        var source = sources.find(null, entity).orElseThrow(VerificationCommandService::missing);
        if (!source.owns(actor) || !owner.visible(actor.id(), source) || !owner.intact(source))
            throw missing();
        var origin = source.origin();
        var input = origin.input();
        var status = "DRAFT";
        Instant submitted = null;
        var actions = List.<ActionInfo>of();
        if (source.submitted()) {
            var row = records.get(source.id(), false);
            if (!source.matches(row)) throw missing();
            status = row.status();
            submitted = row.received();
        } else {
            if (source.localOp() == null || !origin.evidence().equals(access.capture(input, false)))
                throw conflict();
            actions = List.of(submit());
        }
        if (!actor.equals(identity.mobile(null))
                || !owner.visible(actor.id(), source)
                || !source.equals(sources.find(null, entity).orElse(null))) throw missing();
        return new VerificationMobileView(
                source.id(),
                source.entity(),
                source.version(),
                input.target(),
                input.result(),
                origin.evidence().values(),
                input.proposed(),
                origin.filledAt(),
                source.received(),
                source.localOp() == null ? null : input.opId(),
                submitted,
                status,
                photos(source),
                actions);
    }

    public PageResult<VerificationRecordView> page(int page, int size, VerificationStatus status) {
        var actor = identity.web();
        var result = commands.page(page, size, status == null ? null : status.name());
        var rows = result.items().stream().map(v -> project(actor, v)).toList();
        if (!actor.equals(identity.web())) throw missing();
        return new PageResult<>(rows, result.total(), page, size);
    }

    public VerificationRecordView get(UUID id) {
        return project(identity.web(), commands.get(id));
    }

    private Source evidence(UUID actor, VerificationStore.Entry row) {
        var source = sources.find(row.id(), null).orElse(null);
        if (source != null
                && (!source.matches(row) || !owner.visible(actor, source) || !owner.intact(source)))
            throw missing();
        return source;
    }

    private VerificationRecordView project(UUID actor, View view) {
        var row = records.get(view.id(), false);
        if (row.version() != view.version() || !row.status().equals(view.status()))
            throw conflict();
        var source = evidence(actor, row);
        var codes = sources.codes(row.target());
        if (!actor.equals(identity.web()) || !access.readable(actor, row.input(), row.evidence()))
            throw missing();
        return new VerificationRecordView(
                view.id(),
                view.version(),
                row.target(),
                codes.equipCode(),
                codes.locationCode(),
                row.evidence().tag(),
                view.submission().result(),
                view.original(),
                view.submission().proposed(),
                view.installedAt(),
                view.submission().verifiedAt(),
                view.receivedAt(),
                VerificationStatus.valueOf(view.status()),
                view.reviewedAt(),
                view.reviewComment(),
                view.reviewId(),
                view.approvalResult(),
                view.appliedVersion(),
                photos(source),
                view.availableActions());
    }

    public enum Action {
        APPLY,
        REJECT,
        WITHDRAW,
        COMPLETE
    }

    @Transactional
    public VerificationRecordView act(
            UUID id, int version, Action action, String comment, UUID reviewId) {
        var actor = identity.web();
        var row = records.get(id, true);
        if (!access.readable(actor, row.input(), row.evidence())) throw missing();
        var source = evidence(actor, row);
        var result =
                switch (action) {
                    case APPLY -> commands.apply(id, version, comment);
                    case REJECT -> commands.reject(id, version, comment);
                    case WITHDRAW -> commands.withdraw(id, version, reviewId);
                    case COMPLETE -> commands.complete(id, version, reviewId);
                };
        TransactionSynchronizationManager.registerSynchronization(
                new TransactionSynchronization() {
                    @Override
                    public void beforeCommit(boolean readOnly) {
                        if (readOnly
                                || !actor.equals(identity.web())
                                || !Objects.equals(source, evidence(actor, records.get(id, false))))
                            throw missing();
                    }
                });
        return project(actor, result);
    }
}
