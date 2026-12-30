package com.plant.eam.asset.app;

import static com.plant.eam.asset.app.VerificationAccess.*;
import static com.plant.eam.asset.app.VerificationStore.*;

import com.plant.eam.asset.api.EquipmentUpdateRequest;
import com.plant.eam.audit.api.*;
import com.plant.eam.common.*;
import com.plant.eam.common.api.BizException;
import com.plant.eam.common.security.UserPrincipal;
import com.plant.eam.lifecycle.api.ActionInfo;
import java.time.*;
import java.time.temporal.ChronoUnit;
import java.util.*;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.*;
import tools.jackson.databind.ObjectMapper;

/** WP-2.5，Q-691。单据只接收现场事实和建议，原值、办理人和审批依据均由服务端取得。 */
@Service
@Transactional
public class VerificationCommandService {
    public enum Result {
        MATCH,
        MISMATCH,
        NOT_FOUND,
        EXTRA
    }

    @io.swagger.v3.oas.annotations.media.Schema(name = "VerificationTarget")
    public record Target(
            UUID equipmentId,
            Integer equipmentVersion,
            UUID locationId,
            Integer locationVersion,
            UUID installationId) {}

    @io.swagger.v3.oas.annotations.media.Schema(name = "VerificationProposal")
    public record Proposal(
            String name, UUID modelId, String serialNo, String useStatus, String techStatus) {}

    public record Submission(
            UUID opId, Target target, Result result, Proposal proposed, Instant verifiedAt) {}

    public record View(
            UUID id,
            int version,
            Submission submission,
            Proposal original,
            Instant installedAt,
            UUID verifierId,
            Instant receivedAt,
            String status,
            UUID reviewedBy,
            Instant reviewedAt,
            String reviewComment,
            UUID reviewId,
            String approvalResult,
            Integer appliedVersion,
            List<ActionInfo> availableActions) {}

    private final VerificationStore store;
    private final VerificationAccess access;
    private final EquipmentApplicationService applications;
    private final EquipmentUpdateService updates;
    private final EquipmentMasterReviews reviews;
    private final AuditApi audit;
    private final Ids ids;
    private final Clock clock;
    private final ObjectMapper json;

    public VerificationCommandService(
            VerificationStore store,
            VerificationAccess access,
            EquipmentApplicationService applications,
            EquipmentUpdateService updates,
            EquipmentMasterReviews reviews,
            AuditApi audit,
            Ids ids,
            Clock clock,
            ObjectMapper json) {
        this.store = store;
        this.access = access;
        this.applications = applications;
        this.updates = updates;
        this.reviews = reviews;
        this.audit = audit;
        this.ids = ids;
        this.clock = clock;
        this.json = json;
    }

    static BizException missing() {
        return new BizException(CommonErrors.NOT_FOUND);
    }

    static BizException conflict() {
        return new BizException(CommonErrors.VERSION_CONFLICT);
    }

    private static BizException denied() {
        return new BizException(CommonErrors.ACCESS_DENIED);
    }

    private static BizException bad() {
        return new BizException(CommonErrors.BAD_REQUEST);
    }

    private UUID actor(String permission) {
        var user = reviews.actor();
        if (!access.has(user, permission)) throw denied();
        return user;
    }

    private static String text(String value, int length) {
        if (value == null) return null;
        if (value.isBlank() || value.length() > length || value.indexOf(0) >= 0) throw bad();
        return value.strip();
    }

    static Submission validate(Submission input, Clock clock) {
        if (input == null
                || input.opId() == null
                || input.target() == null
                || input.result() == null
                || input.verifiedAt() == null
                || input.verifiedAt().isAfter(clock.instant())) throw bad();
        var t = input.target();
        boolean extra = input.result() == Result.EXTRA;
        if (extra != (t.equipmentId() == null)
                || (extra && t.locationId() == null)
                || (t.equipmentId() == null) != (t.equipmentVersion() == null)
                || (t.locationId() == null) != (t.locationVersion() == null)
                || (t.installationId() != null) != (!extra && t.locationId() != null)
                || (t.equipmentVersion() != null && t.equipmentVersion() < 0)
                || (t.locationVersion() != null && t.locationVersion() < 0)) throw bad();
        var p = input.proposed();
        if (p != null) {
            if (!extra && input.result() != Result.MISMATCH) throw bad();
            if (p.useStatus() != null
                            && !EquipmentStatusChangeService.ALL_USE.contains(p.useStatus())
                    || p.techStatus() != null
                            && !EquipmentStatusChangeService.TECH.contains(p.techStatus()))
                throw bad();
            p =
                    new Proposal(
                            text(p.name(), 100),
                            p.modelId(),
                            text(p.serialNo(), 100),
                            p.useStatus(),
                            p.techStatus());
        } else if (input.result() == Result.MISMATCH) throw bad();
        return new Submission(
                input.opId(),
                t,
                input.result(),
                p,
                input.verifiedAt().truncatedTo(ChronoUnit.MICROS));
    }

    private static boolean changed(Object value, Object original) {
        return value != null && !value.equals(original);
    }

    private static boolean edits(Submission input, Proposal old) {
        var p = input.proposed();
        return input.result() == Result.MISMATCH
                && (changed(p.name(), old.name())
                        || changed(p.serialNo(), old.serialNo())
                        || changed(p.modelId(), old.modelId()));
    }

    public View submit(Submission request) {
        return submit(request, null, null);
    }

    View submit(Submission request, UUID sourceId, Evidence frozen) {
        UUID user = actor(SUBMIT);
        var input = validate(request, clock);
        if (!access.readable(user, input, null)) throw missing();
        var previous = store.replay(user, input.opId());
        if (previous.isPresent()) {
            if (sourceId != null) throw conflict();
            var row = previous.get();
            if (!access.readable(user, row.input(), row.evidence())) throw missing();
            if (!row.input().equals(input)) throw conflict();
            checkCurrent(row, false);
            return view(user, row);
        }
        var evidence = access.capture(input, true);
        if (frozen != null && !frozen.equals(evidence)) throw conflict();
        requireDifference(input, evidence);
        var id = sourceId == null ? ids.newId() : sourceId;
        store.insert(id, user, OffsetDateTime.now(clock), input, evidence);
        return finish(user, id, "submit", SUBMIT);
    }

    static void requireDifference(Submission input, Evidence evidence) {
        var old = evidence.values();
        if (input.result() == Result.MISMATCH
                && !edits(input, old)
                && !changed(input.proposed().useStatus(), old.useStatus())
                && !changed(input.proposed().techStatus(), old.techStatus())) throw bad();
    }

    @Transactional(readOnly = true)
    public View get(UUID id) {
        var user = reviews.actor();
        boolean review = access.has(user, REVIEW);
        if (!review && !access.has(user, SUBMIT)) throw denied();
        var row = store.get(id, false);
        if (!review && !user.equals(row.verifier())) throw missing();
        if (!access.readable(user, row.input(), row.evidence())) throw missing();
        var result = view(user, row);
        if (!user.equals(actor(review ? REVIEW : SUBMIT))
                || !access.readable(user, row.input(), row.evidence())) throw missing();
        return result;
    }

    @Transactional(readOnly = true)
    public List<View> list() {
        return page(1, MAX_PAGE, null).items();
    }

    private static final int MAX_PAGE = 500;

    @Transactional(readOnly = true)
    public PageResult<View> page(int page, int size, String status) {
        var user = actor(REVIEW);
        if (page < 1 || size < 1 || size > MAX_PAGE) throw bad();
        var devices = access.readGrants(user, "EQUIPMENT", "asset:equipment:view");
        var places = access.readGrants(user, "ASSET_LOCATION", "asset:location:view");
        var classes = access.readGrants(user, "ASSET_CLASS", "asset:class:view");
        var window = store.candidates(devices, places, classes, status, (page - 1L) * size, size);
        var visible = new ArrayList<View>();
        for (var row : window.rows()) {
            if (!access.readable(user, row.input(), row.evidence())) throw missing();
            visible.add(view(user, row));
        }
        if (!user.equals(actor(REVIEW))
                || !devices.equals(access.readGrants(user, "EQUIPMENT", "asset:equipment:view"))
                || !places.equals(access.readGrants(user, "ASSET_LOCATION", "asset:location:view"))
                || !classes.equals(access.readGrants(user, "ASSET_CLASS", "asset:class:view")))
            throw missing();
        return new PageResult<>(visible, window.total(), page, size);
    }

    private boolean approved(Entry row) {
        return "APPROVED".equals(row.result())
                && row.completion() != null
                && row.consumed() == null
                && row.reviewedBy().equals(row.applicant())
                && access.approverAuthorized(row);
    }

    private List<ActionInfo> actions(UUID user, Entry row) {
        boolean pending = "PENDING".equals(row.status());
        if ((!pending && !"REFERRED".equals(row.status()))
                || user.equals(row.verifier())
                || !access.has(user, REVIEW)
                || !access.verifierAuthorized(row)
                || !access.current(row)) return List.of();
        var canWrite =
                !edits(row.input(), row.evidence().values()) || access.writable(user, row, EDIT);
        if (!pending) {
            if (canWrite
                    && user.equals(row.applicant())
                    && "PENDING".equals(row.result())
                    && reviews.withdrawable(row.reviewId()))
                return List.of(new ActionInfo("withdraw", "撤回申请", "撤回关联的重要申请，保留原核对记录", false));
            if (canWrite && user.equals(row.applicant()) && approved(row))
                return List.of(new ActionInfo("complete", "办理", "按批准原件办理", false));
            return List.of();
        }
        var actions = new ArrayList<ActionInfo>();
        if (canWrite) actions.add(new ActionInfo("apply", "确认", "确认核对结果", false));
        actions.add(new ActionInfo("reject", "驳回", "驳回核对结果", true));
        return List.copyOf(actions);
    }

    private View view(UUID actor, Entry row) {
        boolean applicant =
                actor.equals(row.applicant())
                        && access.has(actor, REVIEW)
                        && access.writable(actor, row, EDIT);
        return new View(
                row.id(),
                row.version(),
                row.input(),
                row.evidence().values(),
                row.target().installationId() == null ? null : row.evidence().installedAt(),
                row.verifier(),
                row.received(),
                row.status(),
                row.reviewedBy(),
                row.reviewedAt(),
                row.comment(),
                applicant ? row.reviewId() : null,
                applicant ? row.result() : null,
                row.appliedVersion(),
                actions(actor, row));
    }

    private Entry require(UUID actor, UUID id, int version, String status) {
        var row = store.get(id, true);
        if (!access.readable(actor, row.input(), row.evidence())) throw missing();
        if (actor.equals(row.verifier())) throw denied();
        if (row.version() != version || !row.status().equals(status)) throw conflict();
        if (!access.verifierAuthorized(row)) throw missing();
        checkCurrent(row, true);
        return row;
    }

    private void checkCurrent(Entry row, boolean lock) {
        if (row.appliedVersion() == null) {
            if (!row.evidence().equals(access.capture(row.input(), lock))) throw conflict();
            return;
        }
        var t = row.target();
        var input = row.input();
        var written =
                new Target(
                        t.equipmentId(),
                        row.appliedVersion(),
                        t.locationId(),
                        t.locationVersion(),
                        t.installationId());
        var after =
                access.capture(
                        new Submission(
                                input.opId(),
                                written,
                                input.result(),
                                input.proposed(),
                                input.verifiedAt()),
                        lock);
        var evidence = row.evidence();
        var old = evidence.values();
        var proposal = input.proposed();
        var expected =
                new Proposal(
                        Objects.requireNonNullElse(proposal.name(), old.name()),
                        proposal.modelId() == null ? old.modelId() : proposal.modelId(),
                        proposal.serialNo() == null ? old.serialNo() : proposal.serialNo(),
                        old.useStatus(),
                        old.techStatus());
        if (!after.equals(
                new Evidence(
                        expected,
                        evidence.owner(),
                        evidence.specialty(),
                        evidence.domain(),
                        evidence.classification(),
                        evidence.manufacturer(),
                        evidence.locationOwner(),
                        evidence.tag(),
                        evidence.installedAt(),
                        evidence.occupancy()))) throw conflict();
    }

    public View reject(UUID id, int version, String comment) {
        var user = actor(REVIEW);
        var row = require(user, id, version, "PENDING");
        if (comment == null) throw bad();
        store.review(
                row, user, OffsetDateTime.now(clock), "REJECTED", text(comment, 300), null, null);
        return finish(user, id, "reject", REVIEW);
    }

    public View apply(UUID id, int version, String comment) {
        var user = actor(REVIEW);
        var row = require(user, id, version, "PENDING");
        comment = text(comment, 300);
        var old = row.evidence().values();
        String status = "CONFIRMED";
        UUID review = null;
        Integer written = null;
        if (edits(row.input(), old)) {
            requireEdit(user, row);
            var proposed = row.input().proposed();
            var update = new EquipmentUpdateRequest();
            update.setVersion(json.valueToTree(row.target().equipmentVersion()));
            if (changed(proposed.name(), old.name())) update.setName(proposed.name());
            if (changed(proposed.modelId(), old.modelId())) update.setModelId(proposed.modelId());
            if (changed(proposed.serialNo(), old.serialNo()))
                update.setSerialNo(proposed.serialNo());
            if (update.provided("modelId") || update.provided("serialNo")) {
                review =
                        applications.submitVerification(
                                row,
                                update,
                                "现场核对 " + row.id() + (comment == null ? "" : " " + comment));
                status = "REFERRED";
            } else {
                written = updates.update(row.target().equipmentId(), update).version();
                status = "APPLIED";
            }
        }
        store.review(row, user, OffsetDateTime.now(clock), status, comment, review, written);
        return finish(user, id, "apply", REVIEW);
    }

    private void requireEdit(UUID user, Entry row) {
        if (!access.has(user, EDIT)) throw denied();
        if (!access.writable(user, row, EDIT)) throw missing();
    }

    public View withdraw(UUID id, int version, UUID reviewId) {
        var user = actor(REVIEW);
        var row = require(user, id, version, "REFERRED");
        requireEdit(user, row);
        if (!user.equals(row.reviewedBy())
                || !user.equals(row.applicant())
                || !row.reviewId().equals(reviewId)
                || !"PENDING".equals(row.result())) throw conflict();
        reviews.withdraw(reviewId);
        store.withdrawn(row, user, OffsetDateTime.now(clock));
        return finish(user, id, "withdraw", REVIEW);
    }

    public View complete(UUID id, int version, UUID reviewId) {
        var user = actor(REVIEW);
        var row = require(user, id, version, "REFERRED");
        if (!user.equals(row.reviewedBy())) throw denied();
        requireEdit(user, row);
        if (!row.reviewId().equals(reviewId) || !approved(row)) throw conflict();
        var written = applications.applyVerification(row);
        store.complete(row, user, OffsetDateTime.now(clock), written.version());
        return finish(user, id, "complete", REVIEW);
    }

    private View finish(UUID actor, UUID id, String action, String permission) {
        var row = store.get(id, false);
        var auth = SecurityContextHolder.getContext().getAuthentication();
        if (!actor.equals(actor(permission))) throw denied();
        audit.log(
                new AuditCommand(
                        "BUSINESS",
                        "verify." + action,
                        "asset",
                        "ASSET_VERIFY",
                        id,
                        actor,
                        ((UserPrincipal) auth.getPrincipal()).getUsername(),
                        "现场核对",
                        Map.of(
                                "version",
                                row.version(),
                                "status",
                                row.status(),
                                "result",
                                row.input().result().name())));
        Runnable verify =
                () -> {
                    if (!actor.equals(actor(permission))) throw denied();
                    if (!row.equals(store.get(id, false))) throw conflict();
                    if (!access.readable(actor, row.input(), row.evidence())
                            || !access.verifierAuthorized(row)) throw missing();
                    if (row.appliedVersion() != null || row.reviewId() != null)
                        requireEdit(actor, row);
                    if (row.reviewId() != null
                            && (!actor.equals(row.applicant())
                                    || (row.appliedVersion() != null
                                            && (row.consumed() == null
                                                    || !access.approverAuthorized(row)))))
                        throw conflict();
                    checkCurrent(row, false);
                };
        verify.run();
        TransactionSynchronizationManager.registerSynchronization(
                new TransactionSynchronization() {
                    @Override
                    public void beforeCommit(boolean readOnly) {
                        if (readOnly) throw denied();
                        verify.run();
                    }
                });
        return view(actor, row);
    }
}
