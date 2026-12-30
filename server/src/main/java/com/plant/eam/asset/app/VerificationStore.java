package com.plant.eam.asset.app;

import static com.plant.eam.asset.app.VerificationCommandService.*;

import com.plant.eam.common.security.NoDataScope;
import java.sql.*;
import java.time.*;
import java.util.*;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;
import tools.jackson.databind.ObjectMapper;

/** 只读取资产自有表。设备组结果从原审批取，不在核对单复制一份可变的审批状态。 */
@Component
@NoDataScope(reason = "Q-691：内部锁和原件读取仅供核对服务，返回前由 VerificationAccess 依设备、位置、分类与当前身份逐项校验")
class VerificationStore {
    private final JdbcTemplate db;
    private final ObjectMapper json;

    VerificationStore(JdbcTemplate db, ObjectMapper json) {
        this.db = db;
        this.json = json;
    }

    record Evidence(
            Proposal values,
            UUID owner,
            String specialty,
            String domain,
            UUID classification,
            UUID manufacturer,
            UUID locationOwner,
            String tag,
            Instant installedAt,
            UUID occupancy) {}

    record Entry(
            UUID id,
            int version,
            Submission input,
            Evidence evidence,
            UUID verifier,
            Instant received,
            String status,
            UUID reviewedBy,
            Instant reviewedAt,
            String comment,
            UUID reviewId,
            Integer appliedVersion,
            UUID applicant,
            UUID approver,
            String result,
            UUID completion,
            Instant consumed) {
        String origin() {
            return "VERIFY/" + id;
        }

        Target target() {
            return input.target();
        }
    }

    private static Instant instant(ResultSet r, String field) throws SQLException {
        var at = r.getObject(field, OffsetDateTime.class);
        return at == null ? null : at.toInstant();
    }

    private Entry row(ResultSet r, int n) throws SQLException {
        var target =
                new Target(
                        r.getObject("equipment_id", UUID.class),
                        r.getObject("equipment_version", Integer.class),
                        r.getObject("location_id", UUID.class),
                        r.getObject("location_version", Integer.class),
                        r.getObject("installation_id", UUID.class));
        var proposed = r.getString("proposed_changes");
        var input =
                new Submission(
                        r.getObject("op_id", UUID.class),
                        target,
                        Result.valueOf(r.getString("result")),
                        proposed == null ? null : json.readValue(proposed, Proposal.class),
                        instant(r, "verified_at"));
        return new Entry(
                r.getObject("id", UUID.class),
                r.getInt("version"),
                input,
                json.readValue(r.getString("original"), Evidence.class),
                r.getObject("verifier_id", UUID.class),
                instant(r, "created_at"),
                r.getString("status"),
                r.getObject("reviewed_by", UUID.class),
                instant(r, "reviewed_at"),
                r.getString("review_comment"),
                r.getObject("review_id", UUID.class),
                r.getObject("applied_version", Integer.class),
                r.getObject("applicant_id", UUID.class),
                r.getObject("reviewer_id", UUID.class),
                r.getString("approval_result"),
                r.getObject("completion_id", UUID.class),
                instant(r, "applied_at"));
    }

    // ScopeGrant.includesDocument：设备的三维来自同一条授权。历史和当前对象分别核对。
    // 分页与总数使用同一条 SQL、同一可见集合。只为本页构造详情和动作。
    record Window(List<Entry> rows, long total) {}

    Window candidates(
            String equipmentGrants,
            String locationGrants,
            String classGrants,
            String status,
            long offset,
            int size) {
        return db.query(
                """
            with eg as (
                select * from jsonb_to_recordset(?::jsonb) g(all_organizations boolean,org_ids jsonb,
                    all_specialties boolean,specialty_codes jsonb,all_domains boolean,domain_codes jsonb)
            ), pg as (
                select * from jsonb_to_recordset(?::jsonb) g(all_organizations boolean,org_ids jsonb)
            ), cg as (
                select * from jsonb_to_recordset(?::jsonb) g(all_organizations boolean,
                    all_specialties boolean,specialty_codes jsonb,all_domains boolean,domain_codes jsonb)
            ), visible as materialized (
                select v.id,v.verified_at from asset.verify_record v
                left join asset.equipment e on e.id=v.equipment_id
                left join asset.location p on p.id=v.location_id
                left join asset.location cp on cp.id=e.location_id
                left join asset.model m on m.id=(v.proposed_changes->>'modelId')::uuid
                left join asset.equip_class c on c.id=m.class_id
                where (?::text is null or v.status=?)
                  and (v.equipment_id is null or (e.id is not null
                    and exists(select 1 from eg g where (g.all_organizations or jsonb_exists(g.org_ids,e.owner_org_id::text))
                        and (g.all_specialties or jsonb_exists(g.specialty_codes,e.specialty_code))
                        and (g.all_domains or jsonb_exists(g.domain_codes,e.domain_code)))
                    and exists(select 1 from eg g where (g.all_organizations or jsonb_exists(g.org_ids,v.original->>'owner'))
                        and (g.all_specialties or jsonb_exists(g.specialty_codes,v.original->>'specialty'))
                        and (g.all_domains or jsonb_exists(g.domain_codes,v.original->>'domain')))))
                  and (v.location_id is null or (p.id is not null
                    and exists(select 1 from pg g where g.all_organizations or jsonb_exists(g.org_ids,p.effective_owner_org_id::text))
                    and exists(select 1 from pg g where g.all_organizations or jsonb_exists(g.org_ids,v.original->>'locationOwner'))))
                  and (e.location_id is null or (cp.id is not null and exists(select 1 from pg g
                    where g.all_organizations or jsonb_exists(g.org_ids,cp.effective_owner_org_id::text))))
                  and (v.proposed_changes->>'modelId' is null or (c.id is not null
                    and (v.original->>'classification' is null or v.original->>'classification'=c.id::text)
                    and exists(select 1 from cg g where g.all_organizations
                        and (g.all_specialties or jsonb_exists(g.specialty_codes,c.specialty_code))
                        and (g.all_domains or jsonb_exists(g.domain_codes,c.domain_code)))))
            ), slice as (select id from visible order by verified_at desc,id desc offset ? limit ?)
            select totals.n,v.*,r.applicant_id,r.reviewer_id,r.result as approval_result,r.completion_id,l.applied_at
            from (select count(*) n from visible) totals left join slice on true
            left join asset.verify_record v on v.id=slice.id
            left join asset.equipment_review r on r.id=v.review_id
            left join asset.equipment_review_line l on l.review_id=r.id and l.origin=concat('VERIFY/',v.id)
            order by v.verified_at desc,v.id desc
            """,
                rs -> {
                    var rows = new ArrayList<Entry>();
                    long total = 0;
                    while (rs.next()) {
                        total = rs.getLong("n");
                        if (rs.getObject("id") != null) rows.add(row(rs, rows.size()));
                    }
                    return new Window(rows, total);
                },
                equipmentGrants,
                locationGrants,
                classGrants,
                status,
                status,
                offset,
                size);
    }

    private List<Entry> find(UUID id) {
        return db.query(
                """
            select v.*,r.applicant_id,r.reviewer_id,r.result as approval_result,r.completion_id,l.applied_at
            from asset.verify_record v
            left join asset.equipment_review r on r.id=v.review_id
            left join asset.equipment_review_line l on l.review_id=r.id and l.origin=concat('VERIFY/',v.id)
            where v.id=?
            """,
                this::row,
                id);
    }

    Entry get(UUID id, boolean lock) {
        if (id == null) throw missing();
        if (lock
                && db.queryForList(
                                        "select id from asset.verify_record where id=? for update",
                                        UUID.class,
                                        id)
                                .size()
                        != 1) throw missing();
        var rows = find(id);
        if (rows.size() != 1) throw missing();
        return rows.getFirst();
    }

    Optional<Entry> linked(UUID reviewId) {
        return db
                .queryForList(
                        "select id from asset.verify_record where review_id=?",
                        UUID.class,
                        reviewId)
                .stream()
                .findFirst()
                .map(id -> get(id, false));
    }

    Optional<Entry> replay(UUID actor, UUID operation) {
        db.query(
                "select pg_advisory_xact_lock(hashtextextended(?,0))",
                rs -> {},
                "asset.verify/" + actor + "/" + operation);
        return db
                .queryForList(
                        "select id from asset.verify_record where verifier_id=? and op_id=?",
                        UUID.class,
                        actor,
                        operation)
                .stream()
                .findFirst()
                .map(id -> get(id, true));
    }

    void insert(UUID id, UUID actor, OffsetDateTime received, Submission input, Evidence evidence) {
        var t = input.target();
        db.update(
                """
           insert into asset.verify_record(id,created_at,created_by,op_id,equipment_id,equipment_version,location_id,
              location_version,installation_id,result,original,proposed_changes,verifier_id,verified_at)
           values(?,?,?,?,?,?,?,?,?,?,?::jsonb,?::jsonb,?,?)
           """,
                id,
                received,
                actor,
                input.opId(),
                t.equipmentId(),
                t.equipmentVersion(),
                t.locationId(),
                t.locationVersion(),
                t.installationId(),
                input.result().name(),
                json.writeValueAsString(evidence),
                input.proposed() == null ? null : json.writeValueAsString(input.proposed()),
                actor,
                input.verifiedAt().atOffset(ZoneOffset.UTC));
    }

    void review(
            Entry row,
            UUID actor,
            OffsetDateTime at,
            String status,
            String comment,
            UUID reviewId,
            Integer appliedVersion) {
        if (db.update(
                        """
            update asset.verify_record set status=?,reviewed_by=?,reviewed_at=?,review_comment=?,review_id=?,
                applied_version=?,updated_at=?,updated_by=?,version=version+1
            where id=? and version=? and status='PENDING' and verifier_id<>?
            """,
                        status,
                        actor,
                        at,
                        comment,
                        reviewId,
                        appliedVersion,
                        at,
                        actor,
                        row.id(),
                        row.version(),
                        actor)
                != 1) throw conflict();
    }

    void complete(Entry row, UUID actor, OffsetDateTime at, int version) {
        if (db.update(
                        """
            update asset.verify_record v set status='APPLIED',applied_version=?,updated_at=?,updated_by=?,version=version+1
            where v.id=? and v.version=? and v.status='REFERRED' and v.reviewed_by=? and v.review_id=?
              and exists(select 1 from asset.equipment_review_line l where l.review_id=v.review_id
                         and l.origin=? and l.applied_at is not null)
            """,
                        version,
                        at,
                        actor,
                        row.id(),
                        row.version(),
                        actor,
                        row.reviewId(),
                        row.origin())
                != 1) throw conflict();
    }

    void withdrawn(Entry row, UUID user, OffsetDateTime at) {
        if (db.update(
                        """
                update asset.verify_record v set version=version+1,updated_at=?,updated_by=?
                where id=? and version=? and status='REFERRED' and reviewed_by=? and review_id=?
                and exists(select 1 from asset.equipment_review r where r.id=v.review_id and r.result='WITHDRAWN')
                """,
                        at,
                        user,
                        row.id(),
                        row.version(),
                        user,
                        row.reviewId())
                != 1) throw VerificationCommandService.conflict();
    }
}
