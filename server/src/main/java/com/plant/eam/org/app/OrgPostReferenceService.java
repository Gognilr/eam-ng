package com.plant.eam.org.app;

import com.plant.eam.common.security.NoDataScope;
import com.plant.eam.org.api.OrgPostReferenceApi;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.*;

import java.util.UUID;

@Service
@Transactional(propagation = Propagation.MANDATORY)
@NoDataScope(reason = "仅核调用方已持有的组织与岗位二元关系；使用方另锁组织有效性、校验组织范围")
class OrgPostReferenceService implements OrgPostReferenceApi {
    private final JdbcTemplate db;

    OrgPostReferenceService(JdbcTemplate db) {
        this.db = db;
    }

    public boolean belongsTo(UUID postId, UUID organizationId) {
        return !db.queryForList(
                        "select id from sys.org_post where id=? and org_unit_id=?",
                        UUID.class,
                        postId,
                        organizationId)
                .isEmpty();
    }

    public boolean lockActive(UUID postId, UUID organizationId) {
        return !db.queryForList(
                        "select id from sys.org_post where id=? and org_unit_id=? and enabled for"
                                + " share",
                        UUID.class,
                        postId,
                        organizationId)
                .isEmpty();
    }
}
