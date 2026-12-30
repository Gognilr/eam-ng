package com.plant.eam.permit.app;

import com.plant.eam.common.security.NoDataScope;
import com.plant.eam.feature.api.ModuleImpactItem;
import java.util.List;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

@Component
@NoDataScope(reason = "启停影响只计在途总数，不返回原件")
final class PermitImpact implements com.plant.eam.feature.spi.ModuleToggleImpactProvider {
    private final JdbcTemplate db;
    private final java.time.Clock clock;

    PermitImpact(JdbcTemplate db, java.time.Clock clock) {
        this.db = db;
        this.clock = clock;
    }

    public String moduleCode() {
        return "permit";
    }

    public List<ModuleImpactItem> impacts() {
        return List.of(
                new ModuleImpactItem(
                        "ACTIVE",
                        "未办结及待解除许可须逐票核对",
                        db.queryForObject(
                                """
                select count(*) from permit.permit p where status not in ('RETURNED','CANCELLED','CLOSED') or frozen
                or (status in ('CANCELLED','CLOSED') and jsonb_array_length(payload->'plan'->'points')>0
                    and not exists(select 1 from permit.entry e where e.doc_id=p.id and action in ('released','external-close')))
                """,
                                Long.class)));
    }

    @Override
    public String blocker(boolean enable, int version, java.util.UUID actor) {
        boolean pending = impacts().stream().anyMatch(i -> i.count() > 0);
        if (!enable) return pending ? "仍有未结、待解除或待核实的许可，请逐票核实" : null;
        var now = java.time.OffsetDateTime.now(clock);
        var proofs =
                db.queryForList(
                        """
                select approved and independent and drill and (not ? or recovery_verified)
                from permit.activation_proof where operator_id=? and module_version=?
                and valid_from<=? and valid_until>? and withdrawn_at is null limit 2
                """,
                        Boolean.class,
                        pending,
                        actor,
                        version,
                        now,
                        now);
        return proofs.equals(List.of(true)) ? null : "缺少唯一有效的模块启用批准、独立复核、演练或恢复核实依据";
    }
}
