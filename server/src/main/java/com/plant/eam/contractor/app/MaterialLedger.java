package com.plant.eam.contractor.app;

import static com.plant.eam.contractor.app.ContractorAccess.*;

import com.plant.eam.approval.api.*;
import com.plant.eam.asset.api.*;
import com.plant.eam.audit.api.*;
import com.plant.eam.authz.api.*;
import com.plant.eam.common.*;
import com.plant.eam.common.api.*;
import com.plant.eam.common.security.*;
import com.plant.eam.config.api.*;
import com.plant.eam.contractor.api.*;
import com.plant.eam.contractor.app.GateForms.*;
import com.plant.eam.iam.api.*;
import com.plant.eam.integration.api.*;
import com.plant.eam.notify.api.*;
import com.plant.eam.org.api.*;
import com.plant.eam.rule.api.*;
import java.math.BigDecimal;
import java.time.*;
import java.util.*;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
@Transactional
@NoDataScope(reason = "内部行账只接受办理方已核范围并锁定的物资单，不按客户端行号单独查找")
public class MaterialLedger {
    private final JdbcTemplate db;

    public MaterialLedger(JdbcTemplate db) {
        this.db = db;
    }

    public List<MaterialLine> lines(UUID id) {
        return db.query(
                """
            select l.*,case when p.nature='EXTERNAL' then qty_in-qty_out else qty_planned-qty_out end as remaining
            from contractor.material_line l join contractor.material_pass p on p.id=l.pass_id where pass_id=? order by l.id
            """,
                (r, n) ->
                        new MaterialLine(
                                r.getObject("id", UUID.class),
                                r.getString("name"),
                                r.getString("unit"),
                                r.getString("serial_no"),
                                r.getBigDecimal("qty_planned"),
                                r.getBigDecimal("qty_in"),
                                r.getBigDecimal("qty_out"),
                                r.getBigDecimal("qty_returned"),
                                r.getBigDecimal("remaining")),
                id);
    }

    static List<String> options(
            String status, boolean external, boolean back, List<MaterialLine> lines) {
        var result = new ArrayList<String>();
        if (external && "REGISTERED".equals(status)) result.add("IN");
        if ((external ? "IN_PLANT".equals(status) : Set.of("APPROVED", "OUT").contains(status))
                && lines.stream().anyMatch(l -> l.remaining().signum() > 0)) result.add("OUT");
        if (!external
                && back
                && "OUT".equals(status)
                && lines.stream().anyMatch(l -> l.outbound().compareTo(l.returned()) > 0))
            result.add("RETURN");
        if (!result.isEmpty()) result.add("ANOMALY");
        return result;
    }

    String apply(UUID id, String direction, List<Pick> picks) {
        var row =
                db.queryForMap("select * from contractor.material_pass where id=? for update", id);
        var current = lines(id);
        boolean external = "EXTERNAL".equals(row.get("nature")),
                back = (boolean) row.get("needs_return");
        if (!options((String) row.get("status"), external, back, current).contains(direction)
                || picks.isEmpty()
                || picks.stream().map(Pick::lineId).distinct().count() != picks.size())
            throw conflict();
        if ("IN".equals(direction) && current.size() != picks.size()) throw conflict();
        for (var pick : picks) {
            var line =
                    current.stream()
                            .filter(l -> l.id().equals(pick.lineId()))
                            .findFirst()
                            .orElseThrow(ContractorAccess::absent);
            var max =
                    switch (direction) {
                        case "IN" -> line.planned();
                        case "OUT" -> line.remaining();
                        case "RETURN" -> line.outbound().subtract(line.returned());
                        default -> throw conflict();
                    };
            if (!Objects.equals(line.serial(), pick.serial())
                    || pick.quantity().signum() <= 0
                    || pick.quantity().compareTo(max) > 0
                    || line.serial() != null && pick.quantity().compareTo(BigDecimal.ONE) != 0)
                throw conflict();
        }
        for (var pick : picks) {
            if (db.update(
                            """
                update contractor.material_line set qty_in=qty_in+?,qty_out=qty_out+?,qty_returned=qty_returned+?,
                version=version+1,updated_at=current_timestamp where id=? and pass_id=?
                """,
                            "IN".equals(direction) ? pick.quantity() : BigDecimal.ZERO,
                            "OUT".equals(direction) ? pick.quantity() : BigDecimal.ZERO,
                            "RETURN".equals(direction) ? pick.quantity() : BigDecimal.ZERO,
                            pick.lineId(),
                            id)
                    != 1) throw conflict();
        }
        boolean done =
                lines(id).stream()
                        .allMatch(
                                l ->
                                        l.remaining().signum() == 0
                                                && (!back
                                                        || l.outbound().compareTo(l.returned())
                                                                == 0));
        String next = done ? "CLOSED" : external ? "IN_PLANT" : "OUT";
        db.update(
                """
            update contractor.material_pass set status=?,version=version+1,updated_at=current_timestamp,
            closed_at=case when ?='CLOSED' then current_timestamp else null end where id=?
            """,
                next,
                next,
                id);
        return next;
    }
}
