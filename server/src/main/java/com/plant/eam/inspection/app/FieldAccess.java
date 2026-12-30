package com.plant.eam.inspection.app;

import static com.plant.eam.inspection.app.InspectionAccess.*;
import static com.plant.eam.inspection.app.PlanReferences.*;

import com.plant.eam.common.module.SyncExecutionContext;
import com.plant.eam.common.security.*;
import com.plant.eam.iam.api.*;
import com.plant.eam.inspection.app.ExecutionStore.Task;
import com.plant.eam.inspection.domain.CheckRules;
import com.plant.eam.org.api.*;
import java.util.*;
import org.springframework.stereotype.Component;

@Component
class FieldAccess {
    static final String EXECUTE = "inspection:task:execute",
            RECORD = "inspection:record:view",
            PENALTY = "inspection:penalty:view";
    private final InspectionAccess access;
    private final PlanReferences refs;
    private final MobileIdentityApi terminals;
    private final TerminalCapabilityApi nfc;
    private final UserQueryApi accounts;
    private final OrgQueryApi org;
    private final OrgPostReferenceApi posts;
    private final List<DocScopeApi> owners;

    FieldAccess(
            InspectionAccess access,
            PlanReferences refs,
            MobileIdentityApi terminals,
            TerminalCapabilityApi nfc,
            UserQueryApi accounts,
            OrgQueryApi org,
            OrgPostReferenceApi posts,
            List<DocScopeApi> owners) {
        this.access = access;
        this.refs = refs;
        this.terminals = terminals;
        this.nfc = nfc;
        this.accounts = accounts;
        this.org = org;
        this.posts = posts;
        this.owners = List.copyOf(owners);
    }

    UserPrincipal identity(SyncExecutionContext context) {
        var user = access.require(EXECUTE);
        if (verified(context) != user) throw denied();
        return user;
    }

    // 已失去执行权限的在线用户仍须接收本人本机持有编号的撤回，绝不据此签发办理权限。
    UserPrincipal verified(SyncExecutionContext context) {
        var user = access.actor();
        if (user.deviceId() == null
                || user.personId() == null
                || user.orgUnitId() == null
                || user.loginType() == null
                || !Set.of("QR_PIN", "CARD_PIN", "PASSWORD").contains(user.loginType())
                || !CheckRules.controlled(user.deviceKind(), user.deviceMode())
                || !terminals.currentUserWithinTerminalScope()) throw denied();
        var terminal = terminals.currentTerminal();
        var account = accounts.user(user.userId()).orElseThrow(InspectionAccess::denied);
        var person = org.personForSync(user.personId()).orElseThrow(InspectionAccess::denied);
        if (!account.active()
                || !user.userId().equals(account.id())
                || !user.personId().equals(account.personId())
                || !user.personId().equals(person.id())
                || !user.orgUnitId().equals(account.orgUnitId())
                || !user.orgUnitId().equals(person.orgUnitId())
                || !"ACTIVE".equals(person.status())
                || !"ACTIVE".equals(terminal.status())
                || !user.deviceId().equals(terminal.deviceId())
                || !user.deviceMode().equals(terminal.mode())
                || !user.deviceKind().equals(terminal.deviceKind())
                || "SHARED".equals(terminal.mode()) && terminal.ownerOrgId() == null
                || "PERSONAL".equals(terminal.mode())
                        && !user.userId().equals(terminal.ownerUserId())
                || context != null
                        && !context.equals(
                                new SyncExecutionContext(
                                        user.userId(),
                                        user.personId(),
                                        user.orgUnitId(),
                                        user.deviceId(),
                                        terminal.ownerOrgId(),
                                        terminal.ownerUserId(),
                                        user.loginType(),
                                        user.deviceKind(),
                                        user.deviceMode()))
                || access.actor() != user) throw denied();
        return user;
    }

    // P4 拒绝也需正常提交原回执。先无副作用地验证唯一归属和同一授权，再调用正式 WRITE。
    void write(String type, UUID id) {
        var matches = owners.stream().filter(o -> type.equals(o.docType())).toList();
        if (matches.size() != 1 || !access.checker.canRead(type, id)) throw missing();
        var actual = matches.getFirst().scopeOf(id).orElseThrow(InspectionAccess::missing);
        if (!access.scope(type, true).includesDocument(id, actual, true)) throw missing();
        access.checker.requireWrite(type, id);
    }

    void scan() {
        verified(null);
        if (!nfc.lockNfc()) throw denied();
    }

    void require(Task task, UserPrincipal user, boolean scan) {
        var plan = task.plan();
        write(TASK, task.id());
        UUID assigned = plan.execOrgId() != null ? plan.execOrgId() : plan.execPostOrgId();
        if (assigned == null
                || !"ACTIVE".equals(org.unit(assigned).status())
                || !refs.visible(plan, task.snapshot().target())) throw missing();
        if (plan.execOrgId() != null) {
            if (!assigned.equals(user.orgUnitId()) || !org.hasType(assigned, "TEAM"))
                throw missing();
        } else if (plan.execPostId() == null
                || !org.activePost(plan.execPostId())
                || !posts.belongsTo(plan.execPostId(), assigned)
                || !org.currentPostIds(user.personId()).contains(plan.execPostId()))
            throw missing();
        var terminal = terminals.currentTerminal();
        if ("SHARED".equals(terminal.mode()) && !org.isUnder(assigned, terminal.ownerOrgId()))
            throw missing();
        if (scan && !nfc.lockNfc()) throw denied();
        if (access.require(EXECUTE) != user) throw denied();
    }
}
