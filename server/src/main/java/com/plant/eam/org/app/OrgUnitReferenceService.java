package com.plant.eam.org.app;

import com.plant.eam.org.api.OrgUnitReferenceApi;
import java.util.UUID;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.IllegalTransactionStateException;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionSynchronizationManager;

/** Q-435：与组织停用已有FOR UPDATE互斥，引用锁持有到调用事务终态。 */
@Service
@com.plant.eam.common.security.NoDataScope(reason = "内部引用锁只返回启用标志；业务调用方先校验自身对象范围，无列表数据出口")
public class OrgUnitReferenceService implements OrgUnitReferenceApi {
    private final JdbcTemplate jdbc;

    public OrgUnitReferenceService(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    @Override
    @Transactional(propagation = Propagation.MANDATORY)
    public boolean lockActive(UUID organizationId) {
        if (TransactionSynchronizationManager.isCurrentTransactionReadOnly())
            throw new IllegalTransactionStateException("组织引用锁要求已有写事务");
        if (organizationId == null) return false;
        return jdbc
                .query(
                        "select status from sys.org_unit where id=? for share",
                        (rs, index) -> rs.getString(1),
                        organizationId)
                .stream()
                .anyMatch("ACTIVE"::equals);
    }
}
