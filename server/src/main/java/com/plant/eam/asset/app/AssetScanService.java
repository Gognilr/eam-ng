package com.plant.eam.asset.app;

import com.plant.eam.asset.api.AssetScanView;
import com.plant.eam.asset.api.AssetScanView.InspectionStatus;
import com.plant.eam.asset.api.AssetScanView.Installation;
import com.plant.eam.asset.api.AssetScanView.RepairStatus;
import com.plant.eam.common.CommonErrors;
import com.plant.eam.common.api.BizException;
import com.plant.eam.common.security.NoDataScope;
import com.plant.eam.common.security.UserPrincipal;
import com.plant.eam.iam.api.MobileIdentityApi;
import com.plant.eam.org.api.OrgQueryApi;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Clock;
import java.time.OffsetDateTime;
import java.time.temporal.ChronoUnit;
import java.util.UUID;
import java.util.regex.Pattern;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;

@Service
@NoDataScope(reason = "Q-671、B01 §3.6 允许登录人按单一设备码或位置内部编码读取限定简卡，不提供检索、档案及原单")
public class AssetScanService {
    public static final String CONTENT = "^EAM1:(?:EQ:(EQ[0-9]{7})|LOC:([A-Za-z0-9._-]{1,20}))$";
    private static final Pattern CODE = Pattern.compile(CONTENT);

    private final JdbcTemplate jdbc;
    private final MobileIdentityApi terminals;
    private final OrgQueryApi organizations;
    private final Clock clock;

    public AssetScanService(
            JdbcTemplate jdbc,
            MobileIdentityApi terminals,
            OrgQueryApi organizations,
            Clock clock) {
        this.jdbc = jdbc;
        this.terminals = terminals;
        this.organizations = organizations;
        this.clock = clock;
    }

    @Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
    public AssetScanView scan(String content, boolean mobile) {
        var auth = SecurityContextHolder.getContext().getAuthentication();
        if (auth == null
                || !auth.isAuthenticated()
                || !(auth.getPrincipal() instanceof UserPrincipal user))
            throw new BizException(CommonErrors.AUTHENTICATION_REQUIRED);
        if (mobile != (user.deviceId() != null)
                || mobile && !terminals.currentUserWithinTerminalScope())
            throw new BizException(CommonErrors.ACCESS_DENIED);

        var code = CODE.matcher(content);
        if (!code.matches()) throw new BizException(CommonErrors.BAD_REQUEST);
        var asOf = OffsetDateTime.now(clock).truncatedTo(ChronoUnit.MICROS);
        // B01 §3.2、Q-582：先按唯一键定位，两个方向都以 location_id 和半开安装区间交叉核实。
        var rows =
                jdbc.query(
                        """
                with target(equipment_id, location_id) as (
                    select id, location_id from asset.equipment where equip_code=?
                    union all
                    select e.id, l.id from asset.location l
                    left join asset.equipment e on e.location_id=l.id where l.code=?
                )
                select l.code, l.tag_no, l.name location_name,
                       e.equip_code, e.name equipment_name, e.use_status, e.specialty_code,
                       case when l.id is null then e.owner_org_id else l.effective_owner_org_id end owner_id,
                       history.active_count, history.matches_pair,
                       exists(select 1 from asset.install_hist h
                              where h.equipment_id=e.id and h.removed_at<=?) removed,
                       (select max(v.occurred_at) from asset.equipment_event v
                        where v.equipment_id=e.id and not v.voided and v.occurred_at<=?
                          and v.event_type='REPAIR' and v.source_doc_type='WO'
                          and v.source_doc_id is not null) repair_at
                from target t
                left join asset.equipment e on e.id=t.equipment_id
                left join asset.location l on l.id=t.location_id
                cross join lateral (
                    select count(*) active_count,
                           bool_and(h.equipment_id=e.id and h.location_id=l.id and h.installed_at<=?
                                    and h.removed_at is null) matches_pair
                    from asset.install_hist h
                    where (h.equipment_id=e.id or h.location_id=l.id)
                      and (h.removed_at is null or (h.installed_at<=? and h.removed_at>?))
                ) history
                """,
                        (rs, n) -> card(rs, asOf),
                        code.group(1),
                        code.group(2),
                        asOf,
                        asOf,
                        asOf,
                        asOf,
                        asOf);
        if (rows.isEmpty()) throw new BizException(CommonErrors.NOT_FOUND);
        if (rows.size() != 1) throw new BizException(CommonErrors.VERSION_CONFLICT);
        return rows.getFirst();
    }

    private AssetScanView card(ResultSet rs, OffsetDateTime asOf) throws SQLException {
        String equipment = rs.getString("equip_code");
        String location = rs.getString("code");
        boolean installed = equipment != null && location != null;
        if (rs.getLong("active_count") != (installed ? 1 : 0)
                || installed && !rs.getBoolean("matches_pair"))
            throw new BizException(CommonErrors.VERSION_CONFLICT);
        Installation state;
        if (installed) state = Installation.INSTALLED;
        else if (equipment == null) state = Installation.VACANT;
        else state = rs.getBoolean("removed") ? Installation.REMOVED : Installation.NOT_INSTALLED;

        var owner = rs.getObject("owner_id", UUID.class);
        var repair = rs.getObject("repair_at", OffsetDateTime.class);
        var repairStatus = repair == null ? RepairStatus.NO_RECORD : RepairStatus.RECORDED;
        // §3.4 INSPECTION 为专业检验，不能作为日常巡检。
        return new AssetScanView(
                asOf,
                state,
                location,
                rs.getString("tag_no"),
                rs.getString("location_name"),
                equipment,
                rs.getString("equipment_name"),
                rs.getString("use_status"),
                owner == null ? null : organizations.unit(owner).name(),
                rs.getString("specialty_code"),
                equipment == null ? RepairStatus.NOT_APPLICABLE : repairStatus,
                repair,
                equipment == null
                        ? InspectionStatus.NOT_APPLICABLE
                        : InspectionStatus.SOURCE_UNAVAILABLE);
    }
}
