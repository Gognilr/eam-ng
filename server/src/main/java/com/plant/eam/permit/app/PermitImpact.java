package com.plant.eam.permit.app;

import java.util.List;
import com.plant.eam.common.security.NoDataScope;
import com.plant.eam.feature.api.ModuleImpactItem;
import org.springframework.stereotype.Component;
import org.springframework.jdbc.core.JdbcTemplate;

@Component
@NoDataScope(reason="启停影响只计在途总数，不返回原件")
final class PermitImpact implements com.plant.eam.feature.spi.ModuleToggleImpactProvider {
    private final JdbcTemplate db;
    PermitImpact(JdbcTemplate db){this.db=db;}
    public String moduleCode(){return "permit";}
    public List<ModuleImpactItem> impacts(){
        return List.of(new ModuleImpactItem("ACTIVE","未办结及待解除许可须逐票核对",
            db.queryForObject("""
                select count(*) from permit.permit p where status not in ('RETURNED','CANCELLED','CLOSED') or frozen
                or (status in ('CANCELLED','CLOSED') and jsonb_array_length(payload->'plan'->'points')>0
                    and not exists(select 1 from permit.entry e where e.doc_id=p.id and action in ('released','external-close')))
                """,Long.class)));
    }
}
