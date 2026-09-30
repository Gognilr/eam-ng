package com.plant.eam.org.app;

import com.plant.eam.common.api.BizException;
import com.plant.eam.org.api.OrgQueryApi;
import com.plant.eam.org.api.OrgUnitRef;
import com.plant.eam.org.api.PersonRef;
import com.plant.eam.org.api.PersonSyncRef;
import com.plant.eam.org.api.QualificationApi;
import com.plant.eam.org.domain.OrgErrors;
import com.plant.eam.org.spi.OrgQualificationAttachmentPort;
import com.plant.eam.org.spi.OrgQualificationLocationGuard;
import java.time.Clock;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
@Transactional(readOnly = true)
public class OrgQueryService implements OrgQueryApi, QualificationApi {

    private final JdbcTemplate jdbcTemplate;
    private final Clock clock;
    private final ObjectProvider<OrgQualificationAttachmentPort> attachmentProvider;
    private final ObjectProvider<OrgQualificationLocationGuard> locationGuardProvider;

    public OrgQueryService(
            JdbcTemplate jdbcTemplate,
            Clock clock,
            ObjectProvider<OrgQualificationAttachmentPort> attachmentProvider,
            ObjectProvider<OrgQualificationLocationGuard> locationGuardProvider) {
        this.jdbcTemplate = jdbcTemplate;
        this.clock = clock;
        this.attachmentProvider = attachmentProvider;
        this.locationGuardProvider = locationGuardProvider;
    }

    @Override
    public OrgUnitRef unit(UUID id) {
        return jdbcTemplate
                .query(
                        "select id, parent_id, path, depth, code, name, type_code, status, version from sys.org_unit where id = ?",
                        (rs, rowNum) ->
                                new OrgUnitRow(
                                        rs.getObject("id", UUID.class),
                                        rs.getObject("parent_id", UUID.class),
                                        rs.getString("path"),
                                        rs.getInt("depth"),
                                        rs.getString("code"),
                                        rs.getString("name"),
                                        rs.getString("type_code"),
                                        rs.getString("status"),
                                        rs.getLong("version")),
                        id)
                .stream()
                .findFirst()
                .map(this::withTags)
                .orElseThrow(() -> new BizException(OrgErrors.UNIT_NOT_FOUND));
    }

    @Override
    public Optional<OrgUnitRef> unitByCode(String code) {
        if (code == null || code.isBlank()) {
            return Optional.empty();
        }
        return jdbcTemplate
                .query(
                        "select id from sys.org_unit where code = ?",
                        (rs, rowNum) -> rs.getObject("id", UUID.class),
                        code)
                .stream()
                .findFirst()
                .map(this::unit);
    }

    @Override
    public boolean isUnder(UUID unitId, UUID ancestorId) {
        Boolean result =
                jdbcTemplate.queryForObject(
                        "select exists (select 1 from sys.org_unit node join sys.org_unit ancestor on ancestor.id = ? where node.id = ? and node.status = 'ACTIVE' and ancestor.status = 'ACTIVE' and node.path like ancestor.path || '%')",
                        Boolean.class, ancestorId, unitId);
        return Boolean.TRUE.equals(result);
    }

    @Override
    public boolean hasTag(UUID unitId, String tagCode) {
        Boolean result =
                jdbcTemplate.queryForObject(
                        "select exists (select 1 from sys.org_unit_tag ut join sys.org_unit u on u.id = ut.unit_id join sys.org_tag t on t.code = ut.tag_code where ut.unit_id = ? and ut.tag_code = ? and u.status = 'ACTIVE' and t.enabled = true)",
                        Boolean.class,
                        unitId,
                        tagCode);
        return Boolean.TRUE.equals(result);
    }

    @Override
    public boolean hasType(UUID unitId, String typeCode) {
        Boolean result =
                jdbcTemplate.queryForObject(
                        "select exists (select 1 from sys.org_unit u join sys.org_type t on t.code = u.type_code where u.id = ? and u.type_code = ? and u.status = 'ACTIVE' and t.enabled = true)",
                        Boolean.class,
                        unitId,
                        typeCode);
        return Boolean.TRUE.equals(result);
    }

    @Override
    public boolean hasDuty(UUID personId, String dutyCode) {
        LocalDate today = today();
        Boolean result =
                jdbcTemplate.queryForObject(
                        "select exists (select 1 from sys.org_person p join sys.org_person_post pp on pp.person_id = p.id join sys.org_post post on post.id = pp.post_id join sys.org_duty duty on duty.code = post.duty_code where p.id = ? and p.status = 'ACTIVE' and pp.start_date <= ? and (pp.end_date is null or pp.end_date >= ?) and post.enabled = true and duty.code = ? and duty.enabled = true)",
                        Boolean.class,
                        personId,
                        today,
                        today,
                        dutyCode);
        return Boolean.TRUE.equals(result);
    }

    @Override
    public Optional<OrgUnitRef> nearestWithType(UUID unitId, String typeCode) {
        Optional<String> path = unitPath(unitId);
        if (path.isEmpty()) {
            return Optional.empty();
        }
        return jdbcTemplate
                .query(
                        "select id from sys.org_unit where status = 'ACTIVE' and type_code = ? and ? like path || '%' order by depth desc limit 1",
                        (rs, rowNum) -> rs.getObject(1, UUID.class), typeCode, path.get())
                .stream()
                .findFirst()
                .map(this::unit);
    }

    @Override
    public List<PersonRef> personsWithDuty(UUID unitId, String dutyCode) {
        LocalDate today = today();
        return jdbcTemplate.query(
                "select distinct person.id, person.name, person.org_unit_id, person.status from sys.org_person person join sys.org_person_post pp on pp.person_id = person.id join sys.org_post post on post.id = pp.post_id join sys.org_duty duty on duty.code = post.duty_code where post.org_unit_id = ? and duty.code = ? and duty.enabled = true and post.enabled = true and person.status = 'ACTIVE' and pp.start_date <= ? and (pp.end_date is null or pp.end_date >= ?) order by person.name, person.id",
                this::personRef,
                unitId,
                dutyCode,
                today,
                today);
    }

    @Override
    public List<PersonRef> specialtyEngineers(String specialtyCode, UUID deptTagOrgId) {
        Optional<String> path = unitPath(deptTagOrgId);
        if (path.isEmpty()) {
            return List.of();
        }
        return jdbcTemplate.query(
                "select distinct p.id, p.name, p.org_unit_id, p.status from sys.org_person p join sys.org_unit u on u.id = p.org_unit_id where p.status = 'ACTIVE' and u.status = 'ACTIVE' and u.path like ? and p.specialty_codes @> array[?]::varchar[] order by p.name, p.id",
                this::personRef,
                path.get() + "%",
                specialtyCode);
    }

    @Override
    public List<OrgUnitRef> unitsWithTag(String tagCode) {
        return jdbcTemplate
                .query(
                        "select u.id from sys.org_unit u join sys.org_unit_tag ut on ut.unit_id = u.id join sys.org_tag t on t.code = ut.tag_code where u.status = 'ACTIVE' and t.enabled = true and ut.tag_code = ? order by u.code, u.id",
                        (rs, rowNum) -> rs.getObject(1, UUID.class),
                        tagCode)
                .stream()
                .map(this::unit)
                .toList();
    }

    @Override
    public Optional<UUID> supervisorPost(UUID unitId) {
        return jdbcTemplate
                .query(
                        "select supervisor_post_id from sys.org_unit where id = ? and status = 'ACTIVE' and supervisor_post_id is not null",
                        (rs, rowNum) -> rs.getObject(1, UUID.class),
                        unitId)
                .stream()
                .findFirst();
    }

    @Override
    public List<PersonRef> personsWithMinDutyRank(UUID unitId, int minDutyRank) {
        LocalDate today = today();
        return jdbcTemplate.query(
                "select distinct p.id, p.name, p.org_unit_id, p.status from sys.org_person p join sys.org_person_post pp on pp.person_id = p.id join sys.org_post post on post.id = pp.post_id join sys.org_duty duty on duty.code = post.duty_code join sys.org_unit u on u.id = post.org_unit_id where post.org_unit_id = ? and duty.rank >= ? and duty.enabled = true and post.enabled = true and u.status = 'ACTIVE' and p.status = 'ACTIVE' and pp.start_date <= ? and (pp.end_date is null or pp.end_date >= ?) order by p.name, p.id",
                this::personRef,
                unitId,
                minDutyRank,
                today,
                today);
    }

    @Override
    public List<PersonRef> personsWithPost(UUID postId) {
        LocalDate today = today();
        return jdbcTemplate.query(
                "select distinct p.id, p.name, p.org_unit_id, p.status from sys.org_person p join sys.org_person_post pp on pp.person_id = p.id join sys.org_post post on post.id = pp.post_id join sys.org_unit u on u.id = post.org_unit_id where post.id = ? and post.enabled = true and u.status = 'ACTIVE' and p.status = 'ACTIVE' and pp.start_date <= ? and (pp.end_date is null or pp.end_date >= ?) order by p.name, p.id",
                this::personRef,
                postId,
                today,
                today);
    }

    @Override
    public PersonRef person(UUID personId) {
        return jdbcTemplate
                .query(
                        "select id, name, org_unit_id, status from sys.org_person where id = ?",
                        this::personRef,
                        personId)
                .stream()
                .findFirst()
                .orElseThrow(() -> new BizException(OrgErrors.PERSON_NOT_FOUND));
    }

    @Override
    public Optional<PersonSyncRef> personForSync(UUID personId) {
        return jdbcTemplate
                .query(
                        "select id, emp_no, name, org_unit_id, status from sys.org_person where id = ?",
                        (rs, rowNum) ->
                                new PersonSyncRef(
                                        rs.getObject("id", UUID.class),
                                        rs.getString("emp_no"),
                                        rs.getString("name"),
                                        rs.getObject("org_unit_id", UUID.class),
                                        rs.getString("status")),
                        personId)
                .stream()
                .findFirst();
    }

    @Override
    public List<PersonSyncRef> activePersonsInTree(UUID rootUnitId) {
        return unitPath(rootUnitId)
                .map(
                        rootPath ->
                                jdbcTemplate.query(
                                        "select p.id, p.emp_no, p.name, p.org_unit_id, p.status from sys.org_person p join sys.org_unit u on u.id = p.org_unit_id where p.status = 'ACTIVE' and u.status = 'ACTIVE' and u.path like ? order by p.id",
                                        (rs, rowNum) ->
                                                new PersonSyncRef(
                                                        rs.getObject("id", UUID.class),
                                                        rs.getString("emp_no"),
                                                        rs.getString("name"),
                                                        rs.getObject("org_unit_id", UUID.class),
                                                        rs.getString("status")),
                                        rootPath + "%"))
                .orElseGet(List::of);
    }

    @Override
    public List<UUID> currentPostIds(UUID personId) {
        LocalDate today = today();
        return jdbcTemplate.query(
                "select pp.post_id from sys.org_person_post pp join sys.org_person p on p.id = pp.person_id join sys.org_post post on post.id = pp.post_id where pp.person_id = ? and p.status = 'ACTIVE' and post.enabled = true and pp.start_date <= ? and (pp.end_date is null or pp.end_date >= ?)",
                (rs, rowNum) -> rs.getObject(1, UUID.class),
                personId,
                today,
                today);
    }

    @Override
    public List<UUID> currentPostOrgUnitIds(UUID personId) {
        LocalDate today = today();
        return jdbcTemplate.query(
                "select post.org_unit_id from sys.org_person_post pp join sys.org_person p on p.id = pp.person_id join sys.org_post post on post.id = pp.post_id join sys.org_unit u on u.id = post.org_unit_id where pp.person_id = ? and p.status = 'ACTIVE' and post.enabled = true and u.status = 'ACTIVE' and pp.start_date <= ? and (pp.end_date is null or pp.end_date >= ?)",
                (rs, rowNum) -> rs.getObject(1, UUID.class),
                personId,
                today,
                today);
    }

    @Override
    public List<String> specialtyCodes(UUID personId) {
        return jdbcTemplate
                .query(
                        "select specialty_codes from sys.org_person where id = ? and status = 'ACTIVE'",
                        (rs, rowNum) -> {
                            java.sql.Array values = rs.getArray("specialty_codes");
                            return values == null ? new String[0] : (String[]) values.getArray();
                        },
                        personId)
                .stream()
                .flatMap(java.util.Arrays::stream)
                .distinct()
                .sorted()
                .toList();
    }

    @Override
    public boolean activePost(UUID postId) {
        Boolean active =
                jdbcTemplate.queryForObject(
                        "select exists (select 1 from sys.org_post post join sys.org_unit unit on unit.id = post.org_unit_id where post.id = ? and post.enabled = true and unit.status = 'ACTIVE')",
                        Boolean.class,
                        postId);
        return Boolean.TRUE.equals(active);
    }

    @Override
    public Optional<String> unitPath(UUID unitId) {
        return jdbcTemplate
                .query(
                        "select path from sys.org_unit where id = ? and status = 'ACTIVE'",
                        (rs, rowNum) -> rs.getString(1),
                        unitId)
                .stream()
                .findFirst();
    }

    @Override
    public List<UUID> unitsInTree(UUID rootId) {
        return unitPath(rootId)
                .map(
                        rootPath ->
                                jdbcTemplate.query(
                                        "select id from sys.org_unit where status = 'ACTIVE' and path like ? order by depth, sort, name, id",
                                        (rs, rowNum) -> rs.getObject(1, UUID.class),
                                        rootPath + "%"))
                .orElseGet(List::of);
    }

    @Override
    public boolean isValid(
            UUID personId, String qualTypeCode, LocalDate onDate, UUID locationIdOrNull) {
        return isValid(personId, qualTypeCode, onDate, locationIdOrNull, null);
    }

    @Override
    public List<PersonRef> qualifiedPersons(
            String qualTypeCode, UUID locationIdOrNull, LocalDate onDate) {
        return qualifiedPersons(qualTypeCode, locationIdOrNull, onDate, null);
    }

    @Override
    public boolean isValid(
            UUID personId,
            String qualTypeCode,
            LocalDate onDate,
            UUID locationIdOrNull,
            String specialtyCodeOrNull) {
        List<QualificationCandidate> candidates =
                jdbcTemplate.query(
                        "select q.id, t.scope_kind, t.requires_attachment from sys.org_person_qualification q join sys.org_qualification_type t on t.code = q.qual_type_code join sys.org_person p on p.id = q.person_id where q.person_id = ? and q.qual_type_code = ? and q.status = 'VALID' and t.enabled = true and p.status = 'ACTIVE' and q.valid_from <= ? and (q.valid_to is null or q.valid_to >= ?) and (t.scope_kind = 'NONE' or (t.scope_kind = 'LOCATION' and cast(? as uuid) is not null and q.scope_location_ids @> array[cast(? as uuid)]) or (t.scope_kind = 'SPECIALTY' and cast(? as varchar) is not null and q.scope_specialty_codes @> array[cast(? as varchar)]::varchar[])) order by q.id",
                        (rs, rowNum) ->
                                new QualificationCandidate(
                                        rs.getObject("id", UUID.class),
                                        rs.getString("scope_kind"),
                                        rs.getBoolean("requires_attachment")),
                        personId,
                        qualTypeCode,
                        onDate,
                        onDate,
                        locationIdOrNull,
                        locationIdOrNull,
                        specialtyCodeOrNull,
                        specialtyCodeOrNull);
        return candidates.stream()
                .anyMatch(candidate -> qualificationUsable(candidate, locationIdOrNull));
    }

    @Override
    public List<PersonRef> qualifiedPersons(
            String qualTypeCode,
            UUID locationIdOrNull,
            LocalDate onDate,
            String specialtyCodeOrNull) {
        List<QualifiedPersonCandidate> candidates =
                jdbcTemplate.query(
                        "select p.id, p.name, p.org_unit_id, p.status, q.id as qualification_id, t.scope_kind, t.requires_attachment from sys.org_person_qualification q join sys.org_qualification_type t on t.code = q.qual_type_code join sys.org_person p on p.id = q.person_id where q.qual_type_code = ? and q.status = 'VALID' and t.enabled = true and p.status = 'ACTIVE' and q.valid_from <= ? and (q.valid_to is null or q.valid_to >= ?) and (t.scope_kind = 'NONE' or (t.scope_kind = 'LOCATION' and cast(? as uuid) is not null and q.scope_location_ids @> array[cast(? as uuid)]) or (t.scope_kind = 'SPECIALTY' and cast(? as varchar) is not null and q.scope_specialty_codes @> array[cast(? as varchar)]::varchar[])) order by p.name, p.id, q.id",
                        (rs, rowNum) ->
                                new QualifiedPersonCandidate(
                                        new PersonRef(
                                                rs.getObject("id", UUID.class),
                                                rs.getString("name"),
                                                rs.getObject("org_unit_id", UUID.class),
                                                rs.getString("status")),
                                        new QualificationCandidate(
                                                rs.getObject("qualification_id", UUID.class),
                                                rs.getString("scope_kind"),
                                                rs.getBoolean("requires_attachment"))),
                        qualTypeCode,
                        onDate,
                        onDate,
                        locationIdOrNull,
                        locationIdOrNull,
                        specialtyCodeOrNull,
                        specialtyCodeOrNull);
        Map<UUID, PersonRef> result = new LinkedHashMap<>();
        for (QualifiedPersonCandidate candidate : candidates) {
            if (qualificationUsable(candidate.qualification(), locationIdOrNull)) {
                result.putIfAbsent(candidate.person().id(), candidate.person());
            }
        }
        return List.copyOf(result.values());
    }

    private boolean qualificationUsable(
            QualificationCandidate qualification, UUID locationIdOrNull) {
        if ("LOCATION".equals(qualification.scopeKind())) {
            if (locationIdOrNull == null) {
                return false;
            }
            OrgQualificationLocationGuard locationGuard = locationGuardProvider.getIfAvailable();
            if (locationGuard == null
                    || !locationGuard.allLocationsExist(List.of(locationIdOrNull))) {
                return false;
            }
        }
        if (qualification.requiresAttachment()) {
            OrgQualificationAttachmentPort attachmentPort = attachmentProvider.getIfAvailable();
            return attachmentPort != null && attachmentPort.hasAttachment(qualification.id());
        }
        return true;
    }

    private OrgUnitRef withTags(OrgUnitRow unit) {
        Set<String> tags =
                Set.copyOf(
                        jdbcTemplate.query(
                                "select tag_code from sys.org_unit_tag where unit_id = ? order by tag_code",
                                (rs, rowNum) -> rs.getString(1),
                                unit.id()));
        return new OrgUnitRef(
                unit.id(),
                unit.parentId(),
                unit.path(),
                unit.depth(),
                unit.code(),
                unit.name(),
                unit.typeCode(),
                unit.status(),
                unit.version(),
                tags);
    }

    private PersonRef personRef(java.sql.ResultSet rs, int rowNum) throws java.sql.SQLException {
        return new PersonRef(
                rs.getObject("id", UUID.class),
                rs.getString("name"),
                rs.getObject("org_unit_id", UUID.class),
                rs.getString("status"));
    }

    private LocalDate today() {
        return LocalDate.ofInstant(clock.instant(), ZoneId.of("Asia/Shanghai"));
    }

    private record OrgUnitRow(
            UUID id,
            UUID parentId,
            String path,
            int depth,
            String code,
            String name,
            String typeCode,
            String status,
            long version) {}

    private record QualificationCandidate(UUID id, String scopeKind, boolean requiresAttachment) {}

    private record QualifiedPersonCandidate(
            PersonRef person, QualificationCandidate qualification) {}
}
