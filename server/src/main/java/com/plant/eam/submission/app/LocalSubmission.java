package com.plant.eam.submission.app;

import com.plant.eam.audit.api.*;
import com.plant.eam.authz.api.*;
import com.plant.eam.common.*;
import com.plant.eam.common.api.BizException;
import com.plant.eam.common.security.*;
import com.plant.eam.config.api.*;
import com.plant.eam.feature.api.FeatureGuardApi;
import com.plant.eam.hazard.api.HazardMilestone;
import com.plant.eam.iam.api.*;
import com.plant.eam.org.api.*;
import com.plant.eam.report.api.ReportingSourceApi;
import com.plant.eam.submission.domain.Envelope;
import com.plant.eam.submission.domain.Envelope.Field;
import jakarta.validation.constraints.*;
import java.time.*;
import java.util.*;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.*;
import tools.jackson.databind.*;

@Service
@Transactional
@NoDataScope(reason = "按当前任职和动作权限逐件核对原件范围，系统回执仅按绑定来源和持久化版本办理")
public class LocalSubmission {
    private final JdbcTemplate db;
    private final CurrentUserApi current;
    private final PermissionApi rights;
    private final UserQueryApi users;
    private final OrgQueryApi org;
    private final ReportingSourceApi sources;
    private final FeatureGuardApi guard;
    private final ParamApi params;
    private final ObjectMapper json;
    private final Clock clock;
    private final AuditApi audit;

    public LocalSubmission(
            JdbcTemplate db,
            CurrentUserApi current,
            PermissionApi rights,
            UserQueryApi users,
            OrgQueryApi org,
            ReportingSourceApi sources,
            FeatureGuardApi guard,
            ParamApi params,
            ObjectMapper json,
            Clock clock,
            AuditApi audit) {
        this.db = db;
        this.current = current;
        this.rights = rights;
        this.users = users;
        this.org = org;
        this.sources = sources;
        this.guard = guard;
        this.params = params;
        this.json = json;
        this.clock = clock;
        this.audit = audit;
    }

    @io.swagger.v3.oas.annotations.media.Schema(name = "LocalChannelInput")
    public record ChannelInput(
            @NotBlank @Pattern(regexp = "[A-Z][A-Z0-9_]{0,39}") String code,
            @NotBlank @Size(max = 100) String name,
            boolean enabled,
            boolean fault,
            @Min(0) int version) {
        @com.fasterxml.jackson.annotation.JsonAnySetter
        public void unsupported(String field, Object value) {
            throw new IllegalArgumentException("请求包含未经登记的字段");
        }
    }

    @io.swagger.v3.oas.annotations.media.Schema(name = "LocalMappingInput")
    public record MappingInput(
            @NotNull UUID channel,
            String kind,
            String trigger,
            Integer minutes,
            boolean enabled,
            List<Field> fields,
            int version) {
        @com.fasterxml.jackson.annotation.JsonAnySetter
        public void unsupported(String field, Object value) {
            throw new IllegalArgumentException("请求包含未经登记的字段");
        }
    }

    @io.swagger.v3.oas.annotations.media.Schema(name = "LocalLocalChannel")
    public record LocalChannel(
            UUID id,
            String code,
            String name,
            String protocol,
            int version,
            boolean enabled,
            boolean fault) {}

    @io.swagger.v3.oas.annotations.media.Schema(name = "LocalLocalMapping")
    public record LocalMapping(
            UUID id,
            UUID channel,
            String kind,
            String trigger,
            Integer minutes,
            int version,
            boolean enabled,
            List<Field> fields,
            OffsetDateTime watermark,
            UUID owner,
            List<String> availableActions) {}

    @io.swagger.v3.oas.annotations.media.Schema(name = "LocalLocalReceipt")
    public record LocalReceipt(
            UUID id,
            UUID mapping,
            UUID source,
            String status,
            int attempts,
            int version,
            String error,
            String receipt,
            OffsetDateTime retryAt,
            UUID job,
            List<String> availableActions) {}

    @io.swagger.v3.oas.annotations.media.Schema(name = "LocalLocalJob")
    public record LocalJob(
            UUID id,
            UUID mapping,
            String trigger,
            int revision,
            OffsetDateTime created,
            String status,
            int success,
            int failed,
            OffsetDateTime watermark) {}

    @io.swagger.v3.oas.annotations.media.Schema(name = "LocalSubmissionLog")
    public record SubmissionLog(List<LocalReceipt> receipts, List<LocalJob> jobs) {}

    @io.swagger.v3.oas.annotations.media.Schema(name = "LocalSubmissionDesk")
    public record SubmissionDesk(
            boolean enabled,
            List<LocalChannel> channels,
            List<LocalMapping> mappings,
            List<String> availableActions) {}

    @io.swagger.v3.oas.annotations.media.Schema(name = "LocalExecute")
    public record Execute(int version, UUID source) {
        @com.fasterxml.jackson.annotation.JsonAnySetter
        public void unsupported(String field, Object value) {
            throw new IllegalArgumentException("请求包含未经登记的字段");
        }
    }

    @io.swagger.v3.oas.annotations.media.Schema(name = "LocalPreviewRow")
    public record PreviewRow(UUID source, Map<String, String> values) {}

    private static BizException missing() {
        return new BizException(CommonErrors.NOT_FOUND);
    }

    private static BizException conflict() {
        return new BizException(CommonErrors.VERSION_CONFLICT);
    }

    private static void check(boolean ok) {
        if (!ok) throw new BizException(CommonErrors.BAD_REQUEST);
    }

    private static final String CONFIG = "submission:config:edit", LOG = "submission:log:view";

    private OffsetDateTime now() {
        return OffsetDateTime.now(clock);
    }

    private boolean valid(UUID who, String right) {
        var u = users.user(who).filter(UserRef::active).orElse(null);
        return u != null
                && u.personId() != null
                && u.orgUnitId() != null
                && u.restrictedOrgId() == null
                && rights.has(who, right)
                && "ACTIVE".equals(org.person(u.personId()).status())
                && org.currentPostOrgUnitIds(u.personId()).contains(u.orgUnitId());
    }

    private UUID actor(String right) {
        var u = current.current();
        if (u.mustChangePassword()
                || u.deviceId() != null
                || !valid(u.id(), right)
                || !users.user(u.id())
                        .filter(
                                r ->
                                        r.personId().equals(u.personId())
                                                && r.orgUnitId().equals(u.orgUnitId()))
                        .isPresent()) throw new BizException(CommonErrors.ACCESS_DENIED);
        return u.id();
    }

    private void log(String action, UUID who, UUID subject) {
        if (audit.log(
                        new AuditCommand(
                                "BUSINESS",
                                "submission." + action,
                                "submission",
                                null,
                                subject,
                                who,
                                null,
                                "厂内模拟上报",
                                Map.of()))
                == null) throw conflict();
    }

    private boolean enabled() {
        return guard.enabledForWrite("submission");
    }

    private LocalChannel channelRow(java.sql.ResultSet r, int n) throws java.sql.SQLException {
        return new LocalChannel(
                r.getObject("id", UUID.class),
                r.getString("code"),
                r.getString("name"),
                r.getString("protocol"),
                r.getInt("version"),
                r.getBoolean("enabled"),
                r.getBoolean("fault"));
    }

    private LocalMapping mappingRow(java.sql.ResultSet r, int n) throws java.sql.SQLException {
        return new LocalMapping(
                r.getObject("id", UUID.class),
                r.getObject("channel_id", UUID.class),
                r.getString("kind"),
                r.getString("trigger_kind"),
                r.getObject("interval_minutes", Integer.class),
                r.getInt("version"),
                r.getBoolean("enabled"),
                List.of(json.readValue(r.getString("fields"), Field[].class)),
                r.getObject("watermark", OffsetDateTime.class),
                r.getObject("created_by", UUID.class),
                r.getBoolean("enabled") ? List.of("preview", "run") : List.of("preview"));
    }

    private LocalMapping lock(UUID id) {
        return db
                .query(
                        "select * from submission.mapping where id=? for update",
                        this::mappingRow,
                        id)
                .stream()
                .findFirst()
                .orElseThrow(LocalSubmission::missing);
    }

    private LocalChannel route(UUID id) {
        return db
                .query(
                        "select * from submission.channel where id=? for share",
                        this::channelRow,
                        id)
                .stream()
                .findFirst()
                .orElseThrow(LocalSubmission::missing);
    }

    public SubmissionDesk desk() {
        var who = actor(LOG);
        var on = enabled();
        if (!rights.has(who, CONFIG))
            return new SubmissionDesk(on, List.of(), List.of(), List.of());
        return new SubmissionDesk(
                on,
                db.query("select * from submission.channel order by code", this::channelRow),
                db
                        .query(
                                "select * from submission.mapping where created_by=? order by created_at",
                                this::mappingRow,
                                who)
                        .stream()
                        .map(this::display)
                        .toList(),
                List.of("configure"));
    }

    private LocalMapping display(LocalMapping m) {
        var visible = new HashSet<UUID>();
        allowed(m, null).forEach(row -> visible.add(row.id()));
        boolean covered =
                visible.containsAll(
                        db.queryForList(
                                "select source_key from submission.record where mapping_id=?",
                                UUID.class,
                                m.id()));
        return covered
                ? m
                : new LocalMapping(
                        m.id(),
                        m.channel(),
                        m.kind(),
                        m.trigger(),
                        m.minutes(),
                        m.version(),
                        m.enabled(),
                        m.fields(),
                        null,
                        m.owner(),
                        m.availableActions());
    }

    public LocalChannel channel(ChannelInput c) {
        var who = actor(CONFIG);
        var saved =
                db
                        .query(
                                """
            insert into submission.channel(code,name,protocol,enabled,fault,created_by,version)
            select ?,?,'HTTP_JSON',?,?,?,1 where ?=0 or exists(select 1 from submission.channel where code=?)
            on conflict(code) do update set name=excluded.name,enabled=excluded.enabled,fault=excluded.fault,
            version=submission.channel.version+1,updated_at=?,updated_by=? where submission.channel.version=? returning *
            """,
                                this::channelRow,
                                c.code(),
                                c.name(),
                                c.enabled(),
                                c.fault(),
                                who,
                                c.version(),
                                c.code(),
                                now(),
                                who,
                                c.version())
                        .stream()
                        .findFirst()
                        .orElseThrow(LocalSubmission::conflict);
        log("channel", who, saved.id());
        return saved;
    }

    public LocalMapping mapping(MappingInput f) {
        UUID who = actor(CONFIG);
        check(
                f.kind() != null
                        && Set.of("HAZARD", "RISK", "RISK_CHECK").contains(f.kind())
                        && f.trigger() != null
                        && Set.of("EVENT", "MANUAL", "SCHEDULE").contains(f.trigger())
                        && (!"EVENT".equals(f.trigger()) || "HAZARD".equals(f.kind())));
        check(!"SCHEDULE".equals(f.trigger()) || f.minutes() != null && f.minutes() > 0);
        Envelope.validate(f.fields());
        route(f.channel());
        var result =
                db
                        .query(
                                """
            insert into submission.mapping(channel_id,kind,trigger_kind,interval_minutes,enabled,fields,created_by,version,next_at)
            select ?,?,?,?,?,?::jsonb,?,1,? where ?=0 or exists(select 1 from submission.mapping where channel_id=? and kind=? and trigger_kind=?)
            on conflict(channel_id,kind,trigger_kind) do update set interval_minutes=excluded.interval_minutes,enabled=excluded.enabled,
            fields=excluded.fields,version=submission.mapping.version+1,updated_at=?,updated_by=?,next_at=excluded.next_at
            where submission.mapping.version=? and submission.mapping.created_by=? returning *
            """,
                                this::mappingRow,
                                f.channel(),
                                f.kind(),
                                f.trigger(),
                                f.minutes(),
                                f.enabled(),
                                json.writeValueAsString(f.fields()),
                                who,
                                now(),
                                f.version(),
                                f.channel(),
                                f.kind(),
                                f.trigger(),
                                now(),
                                who,
                                f.version(),
                                who)
                        .stream()
                        .findFirst()
                        .orElseThrow(LocalSubmission::conflict);
        log("mapping", who, result.id());
        return display(result);
    }

    private LocalMapping own(UUID id, int version) {
        UUID who = actor(CONFIG);
        if (!enabled()) throw conflict();
        var m = lock(id);
        if (!who.equals(m.owner())) throw missing();
        if (version != m.version()) throw conflict();
        return m;
    }

    private List<ReportingSourceApi.SourceRow> allowed(LocalMapping mapping, UUID source) {
        var rows = sources.permitted(mapping.owner(), mapping.kind(), source);
        return "EVENT".equals(mapping.trigger())
                ? rows.stream().filter(ReportingSourceApi.SourceRow::major).toList()
                : rows;
    }

    public List<PreviewRow> preview(UUID id, Execute input) {
        var m = own(id, input.version());
        var rows = allowed(m, input.source());
        if (input.source() != null && rows.isEmpty()) throw missing();
        if (!rows.equals(allowed(m, input.source()))) throw conflict();
        log("preview", m.owner(), id);
        return rows.stream()
                .limit(5)
                .map(s -> new PreviewRow(s.id(), Envelope.map(m.fields(), s.values())))
                .toList();
    }

    public UUID run(UUID id, Execute input) {
        return process(own(id, input.version()), "MANUAL", input.source(), null);
    }

    private static String hash(String text) {
        try {
            return HexFormat.of()
                    .formatHex(
                            java.security.MessageDigest.getInstance("SHA-256")
                                    .digest(
                                            text.getBytes(
                                                    java.nio.charset.StandardCharsets.UTF_8)));
        } catch (java.security.NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }

    private record State(
            UUID id,
            String status,
            String prior,
            String attempted,
            int attempts,
            OffsetDateTime next) {}

    private State state(java.sql.ResultSet r, int n) throws java.sql.SQLException {
        return new State(
                r.getObject("id", UUID.class),
                r.getString("status"),
                r.getString("last_hash"),
                r.getString("attempt_hash"),
                r.getInt("attempts"),
                r.getObject("next_at", OffsetDateTime.class));
    }

    private UUID process(LocalMapping m, String trigger, UUID source, Integer eventVersion) {
        var route = route(m.channel());
        if (!valid(m.owner(), CONFIG)
                || !Envelope.trigger(m.trigger(), trigger, m.enabled(), route.enabled()))
            throw conflict();
        var rows = allowed(m, source);
        if (source != null && rows.isEmpty()) {
            if (trigger.equals("EVENT") || trigger.equals("RETRY")) return null;
            throw missing();
        }
        if (eventVersion != null && rows.stream().noneMatch(r -> r.version() >= eventVersion))
            return null;
        var delays =
                json.readValue(
                        params.requiredValue("integration.retry-intervals-minutes"),
                        Integer[].class);
        check(Arrays.stream(delays).allMatch(v -> v != null && v > 0));
        var at = now();
        UUID job = null;
        int success = 0, failed = 0;
        OffsetDateTime water = m.watermark();
        boolean gap = false;
        for (var row : rows) {
            var prior =
                    db
                            .query(
                                    "select * from submission.record where mapping_id=? and source_key=? for update",
                                    this::state,
                                    m.id(),
                                    row.id())
                            .stream()
                            .findFirst()
                            .orElse(null);
            if (prior != null
                    && ("HOLD".equals(prior.status())
                            || "FAILED".equals(prior.status())
                                    && prior.next() != null
                                    && prior.next().isAfter(at))) {
                gap = true;
                continue;
            }
            String digest;
            boolean malformed = false;
            try {
                digest = hash(json.writeValueAsString(Envelope.map(m.fields(), row.values())));
            } catch (BizException error) {
                malformed = true;
                digest = hash("invalid/" + row.id() + "/" + row.version() + "/" + m.version());
            }
            var action = Envelope.action(prior == null ? null : prior.prior(), digest);
            if ("SKIP".equals(action)) {
                if (prior != null && !"ACKED".equals(prior.status()))
                    db.update(
                            """
                    update submission.record set status='ACKED',attempts=0,next_at=null,last_error=null,updated_at=?,version=version+1 where id=?
                    """,
                            at,
                            prior.id());
                if (!gap && (water == null || row.updated().isAfter(water))) water = row.updated();
                continue;
            }
            if (job == null)
                job =
                        db.queryForObject(
                                """
                insert into submission.job(mapping_id,trigger_kind,revision,created_by,status) values(?,?,?,?,'RUNNING') returning id
                """,
                                UUID.class,
                                m.id(),
                                trigger,
                                m.version(),
                                m.owner());
            var record =
                    prior == null
                            ? db.queryForObject(
                                    """
                insert into submission.record(mapping_id,source_key,status,created_by) values(?,?,'PENDING',?) returning id
                """,
                                    UUID.class,
                                    m.id(),
                                    row.id(),
                                    m.owner())
                            : prior.id();
            int count =
                    prior == null || !digest.equals(prior.attempted()) ? 1 : prior.attempts() + 1;
            boolean ok = !route.fault() && !malformed;
            String result = Envelope.outcome(ok, count, delays.length + 1);
            String receipt =
                    ok
                            ? "LOCAL-"
                                    + hash(m.id() + "/" + row.id() + "/" + digest).substring(0, 24)
                            : null;
            String failure = ok ? null : malformed ? "映射字段缺失或未配置编码" : "本机模拟故障";
            var retryAt = "FAILED".equals(result) ? at.plusMinutes(delays[count - 1]) : null;
            db.update(
                    """
                update submission.record set last_job_id=?,status=?,attempts=?,attempt_hash=?,last_hash=case when ? then ? else last_hash end,
                 external_id=case when ? then ? else external_id end,last_error=?,next_at=?,updated_at=?,version=version+1 where id=?
                """,
                    job,
                    result,
                    count,
                    digest,
                    ok,
                    digest,
                    ok,
                    receipt,
                    failure,
                    retryAt,
                    at,
                    record);
            db.update(
                    """
                insert into submission.attempt(record_id,job_id,source_version,action,status,digest,receipt,created_by)
                values(?,?,?,?,?,?,?,?)
                """,
                    record,
                    job,
                    row.version(),
                    action,
                    result,
                    digest,
                    receipt,
                    m.owner());
            if (ok) {
                success++;
                if (!gap && (water == null || row.updated().isAfter(water))) water = row.updated();
            } else {
                failed++;
                gap = true;
            }
        }
        // 模拟回执和水位在同一事务中提交。原件、读取权限或模块启用状态变化时整批回滚。
        if (!valid(m.owner(), CONFIG) || !enabled() || !rows.equals(allowed(m, source)))
            throw conflict();
        // 水位只随完整扫描推进。未成功的行独立排队，重复扫描按上次成功摘要过滤。
        if (source != null
                || gap
                || Boolean.TRUE.equals(
                        db.queryForObject(
                                "select exists(select 1 from submission.record where mapping_id=? and status<>'ACKED')",
                                Boolean.class,
                                m.id()))) water = m.watermark();
        db.update(
                """
            update submission.mapping set watermark=?,next_at=case when ? then ? else next_at end where id=?
            """,
                water,
                "SCHEDULE".equals(trigger),
                m.minutes() == null ? null : at.plusMinutes(m.minutes()),
                m.id());
        if (job != null) {
            db.update(
                    "update submission.job set status=?,success=?,failed=?,watermark=?,finished_at=? where id=?",
                    failed == 0 ? "OK" : success > 0 ? "PARTIAL" : "FAILED",
                    success,
                    failed,
                    water,
                    now(),
                    job);
            log("local." + trigger, m.owner(), job);
        }
        return job;
    }

    public void change(UUID id, String action, int version) {
        var who = actor(CONFIG);
        actor(LOG);
        if (!enabled()) throw conflict();
        var mapping =
                db
                        .queryForList(
                                "select mapping_id from submission.record where id=?",
                                UUID.class,
                                id)
                        .stream()
                        .findFirst()
                        .orElseThrow(LocalSubmission::missing);
        var m = lock(mapping);
        if (!who.equals(m.owner())) throw missing();
        var r = db.queryForMap("select * from submission.record where id=? for update", id);
        var source = (UUID) r.get("source_key");
        if (allowed(m, source).isEmpty()) throw missing();
        if (!r.get("version").equals(version)
                || !actions((String) r.get("status")).contains(action)) throw conflict();
        boolean hold = "hold".equals(action);
        if (db.update(
                        "update submission.record set status=?,next_at=?,attempts=0,updated_at=?,updated_by=?,version=version+1 where id=? and version=?",
                        hold ? "HOLD" : "FAILED",
                        hold ? null : now(),
                        now(),
                        who,
                        id,
                        version)
                != 1) throw conflict();
        if ("retry".equals(action)) process(m, "RETRY", source, null);
        log("record." + action, who, id);
    }

    private static List<String> actions(String state) {
        return switch (state) {
            case "HOLD" -> List.of("release", "retry");
            case "FAILED" -> List.of("retry", "hold");
            default -> List.of();
        };
    }

    public SubmissionLog history() {
        var who = actor(LOG);
        var receipts = new ArrayList<LocalReceipt>();
        var jobs = new ArrayList<LocalJob>();
        boolean on = enabled();
        for (var m :
                db.query(
                        "select * from submission.mapping order by created_at", this::mappingRow)) {
            var visible = new HashSet<UUID>();
            sources.permitted(who, m.kind(), null).forEach(s -> visible.add(s.id()));
            var lines =
                    db.query(
                            "select * from submission.record where mapping_id=? order by updated_at desc",
                            (r, n) ->
                                    new LocalReceipt(
                                            r.getObject("id", UUID.class),
                                            m.id(),
                                            r.getObject("source_key", UUID.class),
                                            r.getString("status"),
                                            r.getInt("attempts"),
                                            r.getInt("version"),
                                            r.getString("last_error"),
                                            r.getString("external_id"),
                                            r.getObject("next_at", OffsetDateTime.class),
                                            r.getObject("last_job_id", UUID.class),
                                            on && m.owner().equals(who) && rights.has(who, CONFIG)
                                                    ? actions(r.getString("status"))
                                                    : List.of()),
                            m.id());
            receipts.addAll(lines.stream().filter(r -> visible.contains(r.source())).toList());
            if (lines.isEmpty() || !lines.stream().allMatch(r -> visible.contains(r.source())))
                continue;
            jobs.addAll(
                    db.query(
                            "select * from submission.job where mapping_id=? order by created_at desc",
                            (r, n) ->
                                    new LocalJob(
                                            r.getObject("id", UUID.class),
                                            m.id(),
                                            r.getString("trigger_kind"),
                                            r.getInt("revision"),
                                            r.getObject("created_at", OffsetDateTime.class),
                                            r.getString("status"),
                                            r.getInt("success"),
                                            r.getInt("failed"),
                                            r.getObject("watermark", OffsetDateTime.class)),
                            m.id()));
        }
        return new SubmissionLog(receipts, jobs);
    }

    @org.springframework.modulith.events.ApplicationModuleListener
    public void event(HazardMilestone event) {
        if (!HazardMilestone.MAJOR.equals(event.type()) || !enabled()) return;
        for (var id :
                db.queryForList(
                        "select id from submission.mapping where enabled and trigger_kind='EVENT' order by id",
                        UUID.class)) {
            var m = lock(id);
            if (m.enabled() && valid(m.owner(), CONFIG) && route(m.channel()).enabled())
                process(m, "EVENT", event.hazardId(), event.version());
        }
    }

    public void due() {
        if (!enabled()) return;
        for (var id :
                db.queryForList(
                        """
            select id from submission.mapping m where enabled and ((trigger_kind='SCHEDULE' and next_at<=?)
              or exists(select 1 from submission.record r where r.mapping_id=m.id and r.status='FAILED' and r.next_at<=?))
            order by id for update skip locked
            """,
                        UUID.class,
                        now(),
                        now())) {
            var m = lock(id);
            if (!valid(m.owner(), CONFIG) || !route(m.channel()).enabled()) continue;
            if ("SCHEDULE".equals(m.trigger())
                    && Boolean.TRUE.equals(
                            db.queryForObject(
                                    "select next_at<=? from submission.mapping where id=?",
                                    Boolean.class,
                                    now(),
                                    id))) process(m, "SCHEDULE", null, null);
            else
                for (var source :
                        db.queryForList(
                                "select source_key from submission.record where mapping_id=? and status='FAILED' and next_at<=?",
                                UUID.class,
                                id,
                                now())) process(m, "RETRY", source, null);
        }
    }

    public String readiness() {
        var rows =
                db.query(
                        "select * from submission.mapping where enabled order by id for share",
                        this::mappingRow);
        boolean ready = false;
        for (var mapping : rows) {
            var channel = route(mapping.channel());
            if (!channel.enabled()) continue;
            if (channel.fault() || !valid(mapping.owner(), CONFIG)) return "请核实模拟通道状态及映射维护人的有效授权";
            Envelope.validate(mapping.fields());
            ready = true;
        }
        return ready ? null : "请先配置可用的厂内模拟通道和启用的映射";
    }
}
