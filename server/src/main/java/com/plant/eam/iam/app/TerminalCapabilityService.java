package com.plant.eam.iam.app;

import com.plant.eam.common.security.NoDataScope;
import com.plant.eam.iam.api.*;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.*;

@Service
@NoDataScope(reason = "仅对当前证书认证的终端核对在册能力和归属，不提供设备查询")
class TerminalCapabilityService implements TerminalCapabilityApi {
    private final JdbcTemplate db;
    private final MobileIdentityApi identity;

    TerminalCapabilityService(JdbcTemplate db, MobileIdentityApi identity) {
        this.db = db;
        this.identity = identity;
    }

    @Transactional(propagation = Propagation.MANDATORY)
    public boolean lockForPull() {
        if (!identity.currentUserWithinTerminalScope()) return false;
        var t = identity.currentTerminal();
        return db.queryForList(
                                """
                        select id from sys.iam_device where id=? and device_no=? and status='ACTIVE'
                        and device_kind=? and mode=? and owner_org_id is not distinct from cast(? as uuid)
                        and owner_user_id is not distinct from cast(? as uuid) for no key update
                        """,
                                java.util.UUID.class,
                                t.deviceId(),
                                t.deviceNo(),
                                t.deviceKind(),
                                t.mode(),
                                t.ownerOrgId(),
                                t.ownerUserId())
                        .size()
                == 1;
    }

    @Transactional(propagation = Propagation.MANDATORY)
    public boolean lockNfc() {
        if (!identity.currentUserWithinTerminalScope()) return false;
        var t = identity.currentTerminal();
        return db.queryForList(
                                """
                                select id from sys.iam_device where id=? and device_no=? and status='ACTIVE' and nfc_supported
                                and device_kind=? and mode=? and owner_org_id is not distinct from cast(? as uuid)
                                and owner_user_id is not distinct from cast(? as uuid) for share
                                """,
                                java.util.UUID.class,
                                t.deviceId(),
                                t.deviceNo(),
                                t.deviceKind(),
                                t.mode(),
                                t.ownerOrgId(),
                                t.ownerUserId())
                        .size()
                == 1;
    }
}
