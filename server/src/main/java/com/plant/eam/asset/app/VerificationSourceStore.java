package com.plant.eam.asset.app;

import static com.plant.eam.asset.app.VerificationCommandService.*;

import com.plant.eam.asset.app.VerificationStore.Evidence;
import com.plant.eam.common.security.NoDataScope;
import java.time.*;
import java.util.*;
import java.util.stream.Collectors;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;
import tools.jackson.databind.ObjectMapper;

/** Q-692 同一原件号先绑定现场照片，本人提交后才成为正式单号。 */
@Component
@NoDataScope(reason = "仅按已知原件号、终端单号或唯一编码定位，读取方核对本人本机和原单当前权限")
class VerificationSourceStore {
    record Photo(UUID fileId, String capturedAt, String sha256) {}

    record Origin(
            Submission input,
            Evidence evidence,
            String filledAt,
            String confirmedAt,
            List<Photo> photos) {
        Map<UUID, String> digests() {
            return photos.stream()
                    .collect(Collectors.toUnmodifiableMap(Photo::fileId, Photo::sha256));
        }
    }

    record Source(
            UUID id,
            UUID entity,
            UUID actor,
            UUID device,
            UUID localOp,
            Origin origin,
            Instant received,
            int version,
            UUID record) {
        boolean submitted() {
            return record != null;
        }

        boolean owns(VerificationIdentity.Actor user) {
            return actor.equals(user.id()) && device.equals(user.device());
        }

        boolean matches(VerificationStore.Entry row) {
            var input = origin.input();
            return submitted()
                    && record.equals(row.id())
                    && actor.equals(row.verifier())
                    && origin.evidence().equals(row.evidence())
                    && input.target().equals(row.target())
                    && input.verifiedAt().equals(row.input().verifiedAt())
                    && input.result() == row.input().result()
                    && Objects.equals(input.proposed(), row.input().proposed())
                    && (localOp != null || input.opId().equals(row.input().opId()));
        }
    }

    record Codes(String equipCode, String locationCode) {}

    private final JdbcTemplate db;
    private final ObjectMapper json;

    VerificationSourceStore(JdbcTemplate db, ObjectMapper json) {
        this.db = db;
        this.json = json;
    }

    Optional<Source> find(UUID id, UUID entity) {
        return db
                .query(
                        """
        select * from asset.verify_source where id=? or entity_id=?
        """,
                        (r, n) ->
                                new Source(
                                        r.getObject("id", UUID.class),
                                        r.getObject("entity_id", UUID.class),
                                        r.getObject("created_by", UUID.class),
                                        r.getObject("device_id", UUID.class),
                                        r.getObject("local_op_id", UUID.class),
                                        json.readValue(r.getString("origin"), Origin.class),
                                        r.getObject("created_at", OffsetDateTime.class).toInstant(),
                                        r.getInt("version"),
                                        r.getObject("record_id", UUID.class)),
                        id,
                        entity)
                .stream()
                .findFirst();
    }

    void lock(UUID entity, UUID local) {
        // P4 先锁 opId。按固定顺序串行化同一终端单号和另号重传的本机原件。
        db.query(
                "select pg_advisory_xact_lock(hashtextextended(?,0))",
                rs -> {},
                "asset.verify/entity/" + entity);
        if (local != null)
            db.query(
                    "select pg_advisory_xact_lock(hashtextextended(?,0))",
                    rs -> {},
                    "asset.verify/local/" + local);
    }

    boolean used(UUID local, UUID operation) {
        return Boolean.TRUE.equals(
                db.queryForObject(
                        """
       select exists (select 1 from asset.verify_source where local_op_id in (?,?) or first_op_id in (?,?))
         or exists (select 1 from asset.verify_record where op_id in (?,?))
       """,
                        Boolean.class,
                        local,
                        operation,
                        local,
                        operation,
                        local,
                        operation));
    }

    void save(Source source) {
        db.update(
                """
      insert into asset.verify_source(id,created_at,created_by,entity_id,device_id,local_op_id,first_op_id,origin)
      values(?,?,?,?,?,?,?,?::jsonb)
      """,
                source.id(),
                source.received().atOffset(ZoneOffset.UTC),
                source.actor(),
                source.entity(),
                source.device(),
                source.localOp(),
                source.origin().input().opId(),
                json.writeValueAsString(source.origin()));
    }

    void link(Source source, Instant at) {
        if (db.update(
                        """
       update asset.verify_source set record_id=id,updated_at=?,updated_by=created_by,version=version+1
       where id=? and version=0 and record_id is null and created_by=? and device_id=?
       """,
                        at.atOffset(ZoneOffset.UTC),
                        source.id(),
                        source.actor(),
                        source.device())
                != 1) throw conflict();
    }

    Codes codes(Target target) {
        return db.queryForObject(
                """
       select (select equip_code from asset.equipment where id=?),(select code from asset.location where id=?)
       """,
                (r, n) -> new Codes(r.getString(1), r.getString(2)),
                target.equipmentId(),
                target.locationId());
    }

    Target locate(String equipment, String location) {
        // 原码只定位。位置码仅供 EXTRA，不从位号反查其他实物资料。
        return db
                .query(
                        """
       select e.id,e.version,e.location_id,p.version,
         (select h.id from asset.install_hist h where h.equipment_id=e.id and h.location_id=p.id and h.removed_at is null limit 1)
       from asset.equipment e left join asset.location p on e.location_id=p.id where e.equip_code=?
       union all select null,null,id,version,null from asset.location where code=?
       """,
                        (r, n) ->
                                new Target(
                                        r.getObject(1, UUID.class),
                                        r.getObject(2, Integer.class),
                                        r.getObject(3, UUID.class),
                                        r.getObject(4, Integer.class),
                                        r.getObject(5, UUID.class)),
                        equipment,
                        location)
                .stream()
                .findFirst()
                .orElseThrow(VerificationCommandService::missing);
    }
}
