package com.plant.eam.authz.app;

import com.plant.eam.authz.api.UserScopeApi;
import com.plant.eam.iam.api.UserQueryApi;
import com.plant.eam.org.api.OrgQueryApi;
import com.plant.eam.support.DemoScenarioSupport;
import java.time.Clock;
import java.util.List;
import org.springframework.beans.factory.annotation.Autowired;

/** 为权限场景注入可控的日期与任职来源，不改变生产构造器的可见性。 */
public abstract class ScopeTestSupport extends DemoScenarioSupport {
    @Autowired private UserQueryApi user;

    protected UserScopeApi scopeService(OrgQueryApi organization, Clock at) {
        return new AuthorizationServices(
                jdbcTemplate, user, null, organization, null, List.of(), at, null);
    }
}
