package com.plant.eam.pm.app;

import static com.plant.eam.pm.app.PmStore.*;

import com.plant.eam.authz.api.*;
import com.plant.eam.common.security.*;
import com.plant.eam.config.api.*;
import com.plant.eam.iam.api.UserQueryApi;
import com.plant.eam.inspection.api.ConditionSeries;
import com.plant.eam.inspection.api.ConditionSeries.*;
import com.plant.eam.notify.api.*;
import com.plant.eam.org.api.OrgQueryApi;
import com.plant.eam.pm.domain.ForecastMath.*;
import java.time.*;
import java.util.*;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
@Transactional
@NoDataScope(reason = "调度按冻结安装生成，交互访问按预警、设备及巡检原件逐项授权，配置只读汇总")
public class ForecastPeople {
    private final ConditionSeries source;
    private final PmStore store;
    private final UserQueryApi users;
    private final OrgQueryApi org;
    private final ParamApi params;
    private final PermissionApi rights;
    private final UserScopeApi scopes;
    private final NotifyApi notify;
    private final JdbcTemplate db;

    public ForecastPeople(
            ConditionSeries source,
            PmStore store,
            UserQueryApi users,
            OrgQueryApi org,
            ParamApi params,
            PermissionApi rights,
            UserScopeApi scopes,
            NotifyApi notify,
            JdbcTemplate db) {
        this.store = store;
        this.source = source;
        this.users = users;
        this.org = org;
        this.params = params;
        this.rights = rights;
        this.scopes = scopes;
        this.notify = notify;
        this.db = db;
    }

    private Set<UUID> engineers(Trace trace) {
        var people = new HashSet<UUID>();
        for (var dept : org.unitsWithTag(params.requiredValue("pm.predict.department-tag")))
            org.specialtyEngineers(trace.specialty(), dept.id()).forEach(p -> people.add(p.id()));
        return people;
    }

    public boolean engineer(Trace trace) {
        return engineers(trace).contains(store.user().personId());
    }

    public void notifyRaised(UUID id, Trace trace) {
        var people = engineers(trace);
        org.nearestWithType(trace.owner(), params.requiredValue("pm.predict.owner-type"))
                .ifPresent(
                        unit ->
                                org.personsWithDuty(
                                                unit.id(),
                                                params.requiredValue("pm.predict.owner-duty"))
                                        .forEach(p -> people.add(p.id())));
        for (var person : people)
            users.userOfPerson(person)
                    .ifPresent(
                            user -> {
                                var who = user.id();
                                if (store.active(who)
                                        && store.has(who, "forecast:view")
                                        && rights.has(who, "inspection:record:view")
                                        && store.allows(
                                                who,
                                                "FORECAST",
                                                id,
                                                ForecastLedger.owner(trace),
                                                false)
                                        && scopes.canReadForDelivery(
                                                who, "ASSET_LOCATION", trace.location())
                                        && source.visibleForNotice(who, person, trace)
                                        && db.update(
                                                        "insert into pm.notice values(?,?,?,?) on conflict do nothing",
                                                        id,
                                                        "forecast.raised",
                                                        who,
                                                        store.now())
                                                == 1) {
                                    notify.publish(
                                            new NotifyCommand(
                                                    who,
                                                    "pm.forecast.raised",
                                                    "WARNING",
                                                    "设备状态预测预警",
                                                    "请登录预防维护核对测量趋势和预计触限日期。",
                                                    "PM_FORECAST",
                                                    id));
                                }
                            });
    }
}
