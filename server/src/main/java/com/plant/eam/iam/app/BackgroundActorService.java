package com.plant.eam.iam.app;

import com.plant.eam.common.CommonErrors;
import com.plant.eam.common.api.BizException;
import com.plant.eam.common.security.NoDataScope;
import com.plant.eam.iam.api.*;
import com.plant.eam.org.api.OrgQueryApi;
import java.util.*;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.*;
import org.springframework.transaction.support.*;
import tools.jackson.databind.ObjectMapper;

/** Q-585：显式配置的真实人员关联处理责任账号，无SYSTEM或申请人兜底。 */
@Service
@NoDataScope(reason = "Q-585内部最小身份证明，账号固定绑定/锁定并核人员启用；不返回凭据或授予业务范围")
@Transactional(propagation = Propagation.MANDATORY)
public class BackgroundActorService implements BackgroundActorApi {
    private final JdbcTemplate jdbc;
    private final UserQueryApi users;
    private final OrgQueryApi organizations;
    private final ObjectMapper mapper;

    public BackgroundActorService(
            JdbcTemplate jdbc, UserQueryApi users, OrgQueryApi organizations, ObjectMapper mapper) {
        this.jdbc = jdbc;
        this.users = users;
        this.organizations = organizations;
        this.mapper = mapper;
    }

    public Proof prove(UUID actorId) {
        writable();
        var account =
                jdbc.query(
                        "select to_jsonb(u) from sys.iam_user u where id=? for share",
                        (rs, n) -> mapper.readTree(rs.getString(1)),
                        actorId);
        var user = users.user(actorId).filter(UserRef::active).orElseThrow(this::denied);
        if (account.size() != 1 || user.personId() == null) throw denied();
        var person = organizations.person(user.personId());
        if (person == null
                || !"ACTIVE".equals(person.status())
                || person.name() == null
                || person.name().isBlank()) throw denied();
        var marker = new TransactionSynchronization() {};
        TransactionSynchronizationManager.registerSynchronization(marker);
        Proof result =
                new Proof() {
                    public UUID actorId() {
                        return actorId;
                    }

                    public String operatorName() {
                        return person.name();
                    }

                    public void verify() {
                        writable();
                        if (!TransactionSynchronizationManager.getSynchronizations()
                                        .contains(marker)
                                || !Optional.of(user).equals(users.user(actorId))
                                || !person.equals(organizations.person(user.personId()))
                                || !account.equals(
                                        jdbc.query(
                                                "select to_jsonb(u) from sys.iam_user u where id=?",
                                                (rs, n) -> mapper.readTree(rs.getString(1)),
                                                actorId))) throw denied();
                    }
                };
        result.verify();
        TransactionSynchronizationManager.registerSynchronization(
                new TransactionSynchronization() {
                    @Override
                    public void beforeCommit(boolean readOnly) {
                        result.verify();
                    }
                });
        return result;
    }

    private void writable() {
        if (!TransactionSynchronizationManager.isActualTransactionActive()
                || !TransactionSynchronizationManager.isSynchronizationActive()
                || TransactionSynchronizationManager.isCurrentTransactionReadOnly()) throw denied();
    }

    private BizException denied() {
        return new BizException(CommonErrors.ACCESS_DENIED);
    }
}
