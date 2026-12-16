package com.plant.eam.asset.app;

import com.plant.eam.approval.api.ApplicantReturnApi;
import com.plant.eam.authz.api.PermissionApi;
import com.plant.eam.authz.api.UserScopeApi;
import com.plant.eam.common.CommonErrors;
import com.plant.eam.common.api.BizException;
import com.plant.eam.common.security.DocScopeApi;
import com.plant.eam.common.security.NoDataScope;
import com.plant.eam.common.security.ScopeFilter;
import com.plant.eam.common.security.UserPrincipal;
import com.plant.eam.iam.api.CurrentUser;
import com.plant.eam.lifecycle.api.TodoItem;
import com.plant.eam.lifecycle.spi.LiveTodoProvider;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.UUID;
import java.util.function.Consumer;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.GrantedAuthority;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

/** B01 §4、P2 §2.5：只投影本轮退回本人的申请；审批待审任务与未派人的待执行申请均不在此列。 */
@Component
@Transactional(readOnly = true)
@NoDataScope(reason = "列表和计数同查登录申请人、本轮提交绑定、READ 和 WRITE 的同授权三维范围；首尾复核身份权限")
public class EquipmentChangeReturnTodoProvider implements LiveTodoProvider {
    private static final String DOC_TYPE = "EQUIP_CHANGE";
    private static final String GATE = "APPROVAL";
    private static final List<String> REQUIRED = List.of("asset:change:view", "asset:change:apply");
    // hardcode-ok: 控制单次批量核对的内存开销，并非业务上限。
    private static final int BATCH_SIZE = 128;

    private final JdbcTemplate jdbc;
    private final PermissionApi permissions;
    private final UserScopeApi scopes;
    private final List<DocScopeApi> owners;
    private final ApplicantReturnApi returns;

    public EquipmentChangeReturnTodoProvider(
            JdbcTemplate jdbc,
            PermissionApi permissions,
            UserScopeApi scopes,
            List<DocScopeApi> owners,
            ApplicantReturnApi returns) {
        this.jdbc = jdbc;
        this.permissions = permissions;
        this.scopes = scopes;
        this.owners = List.copyOf(owners);
        this.returns = returns;
    }

    @Override
    public String code() {
        return "asset.change.returned";
    }

    @Override
    public int count(CurrentUser user) {
        return scan(user, Integer.MAX_VALUE, ignored -> {});
    }

    @Override
    public List<TodoItem> list(CurrentUser user, int limit) {
        if (limit <= 0) return List.of();
        var items = new ArrayList<TodoItem>();
        scan(user, limit, row -> items.add(row.item()));
        return List.copyOf(items);
    }

    private int scan(CurrentUser user, int limit, Consumer<Candidate> accept) {
        var auth = SecurityContextHolder.getContext().getAuthentication();
        var before = access(auth, user.id());
        if (before == null) return 0;
        int matched = 0;
        UUID cursor = null;
        while (matched < limit) {
            var page = candidates(before, cursor);
            if (page.isEmpty()) break;
            var returned =
                    returns.returnedToMe(
                            DOC_TYPE, GATE, page.stream().map(Candidate::instanceId).toList());
            // 跨模块核对期间可能已重提或撤销。只交付仍是同一版本、同一绑定和同一范围的行。
            if (!returned.isEmpty()) {
                var stable = new HashSet<>(candidates(before, cursor));
                for (var row : page) {
                    if (row.id().equals(returned.get(row.instanceId())) && stable.contains(row)) {
                        accept.accept(row);
                        if (++matched == limit) break;
                    }
                }
            }
            if (page.size() < BATCH_SIZE) break;
            cursor = page.getLast().id();
        }
        if (!before.equals(access(auth, user.id())))
            throw new BizException(CommonErrors.ACCESS_DENIED);
        return matched;
    }

    // 与 EquipmentChangeActions 一致：DRAFT 只要具备 apply 和申请 WRITE 就能撤销。
    // 报废重提还需设备 WRITE，仍由详情 availableActions 和原提交命令决定，不由待办赋权。
    private Access access(Authentication auth, UUID actor) {
        checkIdentity(auth, actor);
        if (!auth.getAuthorities().stream()
                        .map(GrantedAuthority::getAuthority)
                        .toList()
                        .containsAll(REQUIRED)
                || !permissions.authorities(actor).containsAll(REQUIRED)
                || owners.stream().filter(owner -> DOC_TYPE.equals(owner.docType())).count() != 1)
            return null;
        var read = scopes.scopeOf(actor, DOC_TYPE, false);
        var write = scopes.scopeOf(actor, DOC_TYPE, true);
        checkIdentity(auth, actor);
        if (!valid(read, actor) || !valid(write, actor) || write.grants().isEmpty()) return null;
        return new Access(
                actor,
                read.scopeGrantsJson(),
                read.participantDocIdsArray(),
                write.scopeGrantsJson());
    }

    private void checkIdentity(Authentication expected, UUID actor) {
        if (expected == null
                || expected != SecurityContextHolder.getContext().getAuthentication()
                || !expected.isAuthenticated()
                || !(expected.getPrincipal() instanceof UserPrincipal user)
                || !user.userId().equals(actor)) throw new BizException(CommonErrors.ACCESS_DENIED);
    }

    private boolean valid(ScopeFilter filter, UUID actor) {
        return filter != null && actor.equals(filter.userId()) && DOC_TYPE.equals(filter.docType());
    }

    // Q-583：提交和完成回调各推进一次版本。撤回报废也可回到草稿，须继续核对真实退回事实。
    private List<Candidate> candidates(Access access, UUID cursor) {
        return jdbc.query(
                """
                select c.id, c.version, c.doc_no, c.equipment_name, b.instance_id
                from asset.equipment_change c
                join asset.equipment_change_approval b on b.change_id=c.id and b.source_version=c.version-2
                    and b.gate_code=? and b.created_by=c.applicant_id
                where c.applicant_id=? and c.status='DRAFT' and (cast(? as uuid) is null or c.id>?)
                    and not exists (select 1 from asset.equipment_change_approval newer
                        where newer.change_id=c.id and newer.source_version>b.source_version)
                    and (c.id=any(cast(? as uuid[])) or exists (
                        select 1 from jsonb_to_recordset(cast(? as jsonb))
                        as g(all_organizations boolean,org_ids jsonb,all_specialties boolean,specialty_codes jsonb,all_domains boolean,domain_codes jsonb)
                        where (g.all_organizations or jsonb_exists(g.org_ids,cast(c.owner_org_id as text)))
                            and (g.all_specialties or jsonb_exists(g.specialty_codes,c.specialty_code))
                            and (g.all_domains or jsonb_exists(g.domain_codes,c.domain_code))))
                    and exists (
                        select 1 from jsonb_to_recordset(cast(? as jsonb))
                        as g(all_organizations boolean,org_ids jsonb,all_specialties boolean,specialty_codes jsonb,all_domains boolean,domain_codes jsonb)
                        where (g.all_organizations or jsonb_exists(g.org_ids,cast(c.owner_org_id as text)))
                            and (g.all_specialties or jsonb_exists(g.specialty_codes,c.specialty_code))
                            and (g.all_domains or jsonb_exists(g.domain_codes,c.domain_code)))
                order by c.id limit ?
                """,
                (rs, n) ->
                        new Candidate(
                                rs.getObject("id", UUID.class),
                                rs.getInt("version"),
                                rs.getString("doc_no"),
                                rs.getString("equipment_name"),
                                rs.getObject("instance_id", UUID.class)),
                GATE,
                access.actor(),
                cursor,
                cursor,
                access.participants(),
                access.read(),
                access.write(),
                BATCH_SIZE);
    }

    private record Access(UUID actor, String read, String participants, String write) {}

    private record Candidate(UUID id, int version, String docNo, String name, UUID instanceId) {
        TodoItem item() {
            return new TodoItem(
                    DOC_TYPE,
                    id,
                    docNo,
                    "设备变动申请已退回：" + name,
                    "RETURNED",
                    null,
                    "/asset/changes/" + id);
        }
    }
}
