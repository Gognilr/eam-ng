package com.plant.eam.hazard.app;

import static com.plant.eam.hazard.api.HazardModel.*;
import static com.plant.eam.hazard.api.PreventionModel.*;
import static com.plant.eam.hazard.app.HazardAccess.*;
import static com.plant.eam.hazard.app.PreventionStore.*;
import static com.plant.eam.hazard.domain.GovernanceRules.*;

import com.plant.eam.approval.api.*;
import com.plant.eam.audit.api.*;
import com.plant.eam.common.*;
import com.plant.eam.common.api.*;
import com.plant.eam.common.security.*;
import com.plant.eam.config.api.*;
import com.plant.eam.contractor.api.*;
import com.plant.eam.notify.api.*;
import com.plant.eam.rule.api.*;
import java.time.*;
import java.util.*;
import org.springframework.stereotype.*;
import org.springframework.transaction.annotation.*;
import org.springframework.transaction.support.*;
import tools.jackson.databind.*;

@Component
@NoDataScope(reason = "仅由原单核实或否决触发，原个人来源号经承包商单位人员配对与范围核实")
class HazardViolations {
    private final PreventionStore s;
    private final ViolationBalanceApi balances;

    HazardViolations(PreventionStore s, ViolationBalanceApi balances) {
        this.s = s;
        this.balances = balances;
    }

    void confirm(UserPrincipal p, UUID id, HazardDecision decision) {
        if (decision.participants() == null) return;
        var seen = new HashSet<String>();
        for (var who :
                decision.participants().stream()
                        .sorted(Comparator.comparing(v -> v.person().toString()))
                        .toList()) {
            check(seen.add(who.person() + "/" + who.behavior()));
            var source = s.ids.newId();
            int points = 0;
            if (charge(decision.categoryCode(), who.company())) {
                points =
                        balances.confirmed(
                                who.company(),
                                who.person(),
                                source,
                                decision.categoryCode(),
                                decision.levelCode(),
                                who.behavior());
                if (!balances.matches(who.company(), who.person(), source, points, false))
                    throw changed();
            } else {
                s.catalog.requireEnabledForReference("VIOLATION_BEHAVIOR", who.behavior());
                s.requirePerson(p, who.person(), null);
            }
            s.db.update(
                    """
                insert into hazard.hazard_person(id,created_by,hazard_id,person_id,company_id,behavior_code,points)
                values(?,?,?,?,?,?,?)
                """,
                    source,
                    p.userId(),
                    id,
                    who.person(),
                    who.company(),
                    who.behavior(),
                    points);
        }
    }

    List<ViolationBalance> read(UserPrincipal p, UUID id) {
        return s.db.query(
                "select * from hazard.hazard_person where hazard_id=? order by id",
                (r, n) -> {
                    var company = r.getObject("company_id", UUID.class);
                    var person = r.getObject("person_id", UUID.class);
                    var source = r.getObject("id", UUID.class);
                    int points = r.getInt("points");
                    boolean reversed = r.getBoolean("reversed");
                    if (company == null) s.requirePerson(p, person, null);
                    return new ViolationBalance(
                            source,
                            company,
                            person,
                            r.getString("behavior_code"),
                            points,
                            reversed,
                            company == null
                                    || balances.matches(company, person, source, points, reversed));
                },
                id);
    }

    void reverse(UserPrincipal actor, UUID id) {
        for (var row : read(actor, id)) {
            if (!row.matched()) throw changed();
            if (row.company() != null && !row.reversed())
                balances.reverse(row.company(), row.person(), row.source(), row.points());
        }
        s.db.update(
                "update hazard.hazard_person set reversed=true,version=version+1,updated_at=?,updated_by=? where hazard_id=? and not reversed",
                s.now(),
                actor.userId(),
                id);
    }
}
