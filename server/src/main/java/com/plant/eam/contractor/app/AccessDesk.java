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
import com.plant.eam.contractor.domain.VideoPort;
import com.plant.eam.iam.api.*;
import com.plant.eam.integration.api.*;
import com.plant.eam.notify.api.*;
import com.plant.eam.org.api.*;
import com.plant.eam.rule.api.*;
import java.time.*;
import java.util.*;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.databind.ObjectMapper;

@Service
@Transactional
@NoDataScope(reason = "按当前办理人、单据属地和专业复核范围，后台动作只用锁定的原件")
public class AccessDesk implements VideoApi {
    private final JdbcTemplate db;
    private final ContractorAccess access;
    private final GateAccess guard;
    private final LocationApi locations;
    private final AccessLedger ledger;
    private final GateStation station;
    private final FileContentApi binary;
    private final IntegrationModeApi integration;
    private final ObjectProvider<VideoPort> video;
    private final ObjectMapper json;

    public AccessDesk(
            JdbcTemplate db,
            ContractorAccess access,
            GateAccess guard,
            LocationApi locations,
            AccessLedger ledger,
            GateStation station,
            FileContentApi binary,
            IntegrationModeApi integration,
            ObjectProvider<VideoPort> video,
            ObjectMapper json) {
        this.db = db;
        this.access = access;
        this.guard = guard;
        this.locations = locations;
        this.ledger = ledger;
        this.station = station;
        this.binary = binary;
        this.integration = integration;
        this.video = video;
        this.json = json;
    }

    private boolean visible(UUID location) {
        return scopes.getObject().canReadForDelivery(access.actor(), "ASSET_LOCATION", location);
    }

    @org.springframework.beans.factory.annotation.Autowired
    private ObjectProvider<UserScopeApi> scopes;

    public List<GateMap> maps(boolean cameras) {
        access.require(cameras ? "video:config" : "access:config");
        var sql =
                cameras
                        ? """
            select c.location_id,z.location_name,c.channel,c.enabled,c.version,false from contractor.camera c
            join contractor.access_group z on z.location_id=c.location_id
            """
                        : "select location_id,location_name,group_code,enabled,version,key_area from contractor.access_group";
        return db
                .query(
                        sql,
                        (r, n) ->
                                new GateMap(
                                        r.getObject(1, UUID.class),
                                        r.getString(2),
                                        r.getString(3),
                                        r.getBoolean(6),
                                        r.getBoolean(4),
                                        r.getInt(5)))
                .stream()
                .filter(m -> visible(m.locationId()))
                .toList();
    }

    public void map(boolean camera, Mapping input) {
        var actor = access.require(camera ? "video:config" : "access:config");
        var location = locations.get(input.locationId());
        var owner = location.effectiveOwnerOrgId();
        if (!"ACTIVE".equals(location.status()) || owner == null || !visible(location.id()))
            throw absent();
        int count;
        if (camera) {
            if (!db.queryForObject(
                    "select exists(select 1 from contractor.access_group where location_id=? and owner_org_id=?)",
                    Boolean.class,
                    location.id(),
                    owner)) throw absent();
            count =
                    db.update(
                            """
                insert into contractor.camera(location_id,owner_org_id,channel,enabled,created_by) values(?,?,?,?,?)
                on conflict(location_id) do update set channel=excluded.channel,enabled=excluded.enabled,
                updated_by=excluded.created_by,updated_at=current_timestamp,version=contractor.camera.version+1
                where contractor.camera.version=? and contractor.camera.owner_org_id=excluded.owner_org_id
                """,
                            location.id(),
                            owner,
                            input.code(),
                            input.enabled(),
                            actor,
                            input.version());
        } else {
            if (db.queryForObject(
                    """
                select exists(select 1 from contractor.access_grant where location_id=? and (desired or state<>'REVOKED'))
                """,
                    Boolean.class,
                    location.id())) throw conflict();
            count =
                    db.update(
                            """
                insert into contractor.access_group(location_id,owner_org_id,location_name,group_code,key_area,enabled,created_by)
                values(?,?,?,?,?,?,?) on conflict(location_id) do update set group_code=excluded.group_code,
                key_area=excluded.key_area,enabled=excluded.enabled,location_name=excluded.location_name,
                updated_by=excluded.created_by,updated_at=current_timestamp,version=contractor.access_group.version+1
                where contractor.access_group.version=? and contractor.access_group.owner_org_id=excluded.owner_org_id
                """,
                            location.id(),
                            owner,
                            location.name(),
                            input.code(),
                            input.keyArea(),
                            input.enabled(),
                            actor,
                            input.version());
        }
        if (count != 1) throw conflict();
        access.log(camera ? "video.config" : "access.config", input.locationId());
    }

    private String channel(UUID id) {
        access.require("video:view");
        var location = locations.get(id);
        if (!integration.mode("VIDEO").enabled() || !"ACTIVE".equals(location.status()))
            throw absent();
        return db
                .queryForList(
                        "select channel from contractor.camera where location_id=? and owner_org_id=? and enabled",
                        String.class,
                        id,
                        location.effectiveOwnerOrgId())
                .stream()
                .findFirst()
                .orElseThrow(ContractorAccess::absent);
    }

    public Optional<String> playback(UUID id, OffsetDateTime at) {
        access.require("video:view");
        if (!integration.mode("VIDEO").enabled() || video.getIfUnique() == null)
            return Optional.empty();
        String url = video.getObject().playback(channel(id), at);
        if (url == null || !url.matches("/api/v1/contractor/video/stream/[a-zA-Z0-9_-]+"))
            throw conflict();
        access.log("video.playback", id);
        return Optional.of(url);
    }

    public UUID capture(UUID id, String type, UUID doc) {
        var channel = channel(id);
        if (video.getIfUnique() == null
                || !scopes.getObject().canReadForDelivery(access.actor(), type, doc))
            throw absent();
        access.log("video.capture", doc);
        return video.getObject().capture(channel, type, doc);
    }

    public AccessReport report() {
        access.require("access:config");
        var maps = maps(false);
        var grants = new ArrayList<GrantRow>();
        for (var row :
                db.queryForList(
                        """
            select e.id,e.owner_org_id,e.specialty_code,g.person_id,g.pass_id,g.group_code,g.desired,g.state,g.valid_to,g.receipt_at
            from contractor.access_grant g join contractor.pass p on p.id=g.pass_id join contractor.entry_permit e on e.id=p.entry_id
            order by g.updated_at desc
            """)) {
            if (!guard.visible(GateAccess.ENTRY, row, false)
                    || maps.stream().noneMatch(m -> m.code().equals(row.get("group_code"))))
                continue;
            var time = (java.sql.Timestamp) row.get("receipt_at");
            grants.add(
                    new GrantRow(
                            (UUID) row.get("person_id"),
                            (UUID) row.get("pass_id"),
                            (String) row.get("group_code"),
                            (boolean) row.get("desired"),
                            (String) row.get("state"),
                            GateAccess.date(row, "valid_to"),
                            time == null ? null : time.toInstant().atOffset(ZoneOffset.UTC)));
        }
        var differences =
                db
                        .query(
                                "select person_id,group_code,expected,actual from contractor.access_diff where resolved_at is null",
                                (r, n) ->
                                        new Difference(
                                                r.getObject(1, UUID.class),
                                                r.getString(2),
                                                r.getObject(3, LocalDate.class),
                                                r.getObject(4, LocalDate.class)))
                        .stream()
                        .filter(d -> maps.stream().anyMatch(m -> m.code().equals(d.groupCode())))
                        .filter(
                                d ->
                                        grants.stream()
                                                .anyMatch(
                                                        g ->
                                                                g.personId().equals(d.personId())
                                                                        && g.groupCode()
                                                                                .equals(
                                                                                        d
                                                                                                .groupCode())))
                        .toList();
        return new AccessReport(
                ledger.adapter().mode(),
                ledger.settings().status(),
                ledger.manual(),
                maps,
                grants,
                differences);
    }

    public byte[] export() {
        var report = report();
        if (report.mode().equals("ICC_API")) throw conflict();
        Set<UUID> batch = null;
        if (report.mode().equals("FILE")) {
            prepareExchange();
            batch =
                    new HashSet<>(
                            db.queryForList(
                                    """
                select g.pass_id from contractor.access_file f
                join contractor.access_grant g on f.changes @> jsonb_build_array(g.id)
                where f.run_on=? and g.state='EXPORT_PENDING'
                """,
                                    UUID.class,
                                    access.day()));
        }
        var data = new LinkedHashMap<String, GateReports.Exchange>();
        for (var g : report.grants()) {
            if (batch != null && !batch.contains(g.passId())) continue;
            var key = g.personId() + ":" + g.groupCode();
            if (data.containsKey(key)) continue;
            // 合并窗口前必须能查看这个人同组所有证，避免跨范围导出或把不可见的另一证误列为撤销。
            boolean hidden =
                    db
                            .queryForList(
                                    """
                select e.* from contractor.access_grant g join contractor.pass p on p.id=g.pass_id
                join contractor.entry_permit e on e.id=p.entry_id where g.person_id=? and g.group_code=?
                """,
                                    g.personId(),
                                    g.groupCode())
                            .stream()
                            .anyMatch(row -> !guard.visible(GateAccess.ENTRY, row, false));
            if (hidden) continue;
            var end = ledger.expected(g.personId(), g.groupCode());
            if (end != null
                    && !report.grants().stream()
                            .anyMatch(
                                    v ->
                                            v.personId().equals(g.personId())
                                                    && v.groupCode().equals(g.groupCode())
                                                    && v.desired()
                                                    && v.until().equals(end))) continue;
            var info =
                    db.queryForMap(
                            "select name,face from contractor.ext_person where id=? and consent_id is not null",
                            g.personId());
            data.put(
                    key,
                    new GateReports.Exchange(
                            g.personId(),
                            end == null ? "" : (String) info.get("name"),
                            g.groupCode(),
                            end,
                            end == null ? null : binary.decrypt((byte[]) info.get("face"))));
        }
        access.log("access.export", access.actor());
        return GateReports.exchange(new ArrayList<>(data.values()));
    }

    @Scheduled(cron = "0 0 6 * * *", zone = "Asia/Shanghai")
    public void prepareExchange() {
        if (!ledger.adapter().mode().equals("FILE")) return;
        db.update(
                """
            insert into contractor.access_file(run_on,changes)
            select ?,coalesce(jsonb_agg(id),'[]'::jsonb) from contractor.access_grant where state='EXPORT_PENDING'
            on conflict(run_on) do update set changes=excluded.changes,updated_at=current_timestamp,version=contractor.access_file.version+1
            """,
                access.day());
    }

    public void events(EventFile input) {
        var actor = access.require("access:config");
        if (!ledger.adapter().mode().equals("FILE")) throw conflict();
        for (var event : input.events()) {
            if (!visible(event.locationId())) throw absent();
            station.accept("FILE", event, actor);
        }
        access.log("access.import", actor);
    }
}
