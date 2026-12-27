package com.plant.eam.org.app;

import com.plant.eam.common.security.*;
import com.plant.eam.org.api.OrgVisibleEmployeeApi;
import com.plant.eam.org.spi.OrgPersonReferenceAccessGuard;
import java.util.*;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionSynchronizationManager;

/** 工号全表唯一，预览和确认均须通过原人员查看守卫，确认时锁住对应人员。 */
@Service
@NoDataScope(reason = "只查单一工号对应的标识，按人员组织与 ORG_PERSON 范围过滤，再经原人员权限及对象守卫复核")
public class OrgVisibleEmployeeService implements OrgVisibleEmployeeApi {
    private final JdbcTemplate jdbc;
    private final List<OrgPersonReferenceAccessGuard> guards;

    public OrgVisibleEmployeeService(
            JdbcTemplate jdbc, List<OrgPersonReferenceAccessGuard> guards) {
        this.jdbc = jdbc;
        this.guards = List.copyOf(guards);
    }

    @Override
    public Optional<UUID> uniqueVisible(String employeeNo, ScopeFilter read, boolean lock) {
        var auth = SecurityContextHolder.getContext().getAuthentication();
        if (employeeNo == null
                || employeeNo.isBlank()
                || auth == null
                || !auth.isAuthenticated()
                || !(auth.getPrincipal() instanceof UserPrincipal actor)
                || actor.userId() == null
                || read == null
                || !"ORG_PERSON".equals(read.docType())
                || !actor.userId().equals(read.userId())
                || guards.size() != 1) return Optional.empty();
        record Person(UUID id, UUID org) {}
        var rows =
                jdbc.query(
                        "select id,org_unit_id from sys.org_person where emp_no=?",
                        (rs, n) ->
                                new Person(
                                        rs.getObject(1, UUID.class), rs.getObject(2, UUID.class)),
                        employeeNo);
        if (rows.size() != 1 || !read.includes(rows.getFirst().org())) return Optional.empty();
        var person = rows.getFirst();
        var guard = guards.getFirst();
        if (!actor.userId().equals(guard.requireReadable(person.id()))) return Optional.empty();
        if (lock
                && (!TransactionSynchronizationManager.isActualTransactionActive()
                        || TransactionSynchronizationManager.isCurrentTransactionReadOnly()
                        || jdbc.queryForList(
                                                "select id from sys.org_person where id=? and emp_no=? and org_unit_id=? for share",
                                                UUID.class,
                                                person.id(),
                                                employeeNo,
                                                person.org())
                                        .size()
                                != 1
                        || !actor.userId().equals(guard.requireReadable(person.id()))))
            return Optional.empty();
        return auth == SecurityContextHolder.getContext().getAuthentication()
                ? Optional.of(person.id())
                : Optional.empty();
    }
}
