package com.plant.eam.org.app;

import com.plant.eam.audit.api.AuditApi;
import com.plant.eam.audit.api.AuditCommand;
import com.plant.eam.common.Ids;
import com.plant.eam.common.PageQuery;
import com.plant.eam.common.PageResult;
import com.plant.eam.common.api.BizException;
import com.plant.eam.common.api.SensitiveFieldApi;
import com.plant.eam.common.security.DataScope;
import com.plant.eam.common.security.ScopeFilter;
import com.plant.eam.common.security.UserPrincipal;
import com.plant.eam.org.api.OrgAccessDataChanged;
import com.plant.eam.org.api.OrgQueryApi;
import com.plant.eam.org.api.PersonRef;
import com.plant.eam.org.api.QualificationApi;
import com.plant.eam.org.domain.OrgErrors;
import com.plant.eam.org.spi.OrgPersonAttachmentPort;
import java.sql.Array;
import java.sql.PreparedStatement;
import java.sql.SQLException;
import java.sql.Types;
import java.time.Clock;
import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.namedparam.MapSqlParameterSource;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
public class OrgPersonService {

    private final JdbcTemplate jdbcTemplate;
    private final NamedParameterJdbcTemplate namedJdbcTemplate;
    private final Ids ids;
    private final Clock clock;
    private final AuditApi auditApi;
    private final SensitiveFieldApi cipher;
    private final OrgQueryApi orgQueryApi;
    private final QualificationApi qualificationApi;
    private final ObjectProvider<OrgPersonAttachmentPort> attachmentProvider;
    private final ApplicationEventPublisher eventPublisher;

    public OrgPersonService(
            JdbcTemplate jdbcTemplate,
            Ids ids,
            Clock clock,
            AuditApi auditApi,
            SensitiveFieldApi cipher,
            OrgQueryApi orgQueryApi,
            QualificationApi qualificationApi,
            ObjectProvider<OrgPersonAttachmentPort> attachmentProvider,
            ApplicationEventPublisher eventPublisher) {
        this.jdbcTemplate = jdbcTemplate;
        this.namedJdbcTemplate = new NamedParameterJdbcTemplate(jdbcTemplate);
        this.ids = ids;
        this.clock = clock;
        this.auditApi = auditApi;
        this.cipher = cipher;
        this.orgQueryApi = orgQueryApi;
        this.qualificationApi = qualificationApi;
        this.attachmentProvider = attachmentProvider;
        this.eventPublisher = eventPublisher;
    }

    @Transactional(readOnly = true)
    @DataScope(docType = "ORG_PERSON")
    public PageResult<PersonView> persons(
            PageQuery page, UUID orgUnitId, String status, String search, ScopeFilter scopeFilter) {
        String normalizedSearch = search == null || search.isBlank() ? null : search.strip();
        String normalizedStatus = status == null || status.isBlank() ? "ACTIVE" : status;
        if (!"ACTIVE".equals(normalizedStatus) && !"LEFT".equals(normalizedStatus)) {
            throw new BizException(OrgErrors.PERSON_NOT_FOUND);
        }
        if (!scopeFilter.allOrganizations() && scopeFilter.orgIds().isEmpty()) {
            return new PageResult<>(List.of(), 0, page.page(), page.size());
        }
        MapSqlParameterSource parameters =
                new MapSqlParameterSource("orgUnitId", orgUnitId)
                        .addValue("status", normalizedStatus)
                        .addValue("search", normalizedSearch);
        String countSql =
                scopeFilter.allOrganizations()
                        ? "select count(*) from sys.org_person p where (cast(:orgUnitId as uuid) is null or p.org_unit_id = cast(:orgUnitId as uuid)) and p.status = :status and (cast(:search as varchar) is null or p.name ilike '%' || cast(:search as varchar) || '%' or p.emp_no ilike '%' || cast(:search as varchar) || '%')"
                        : "select count(*) from sys.org_person p where p.org_unit_id in (:orgIds) and (cast(:orgUnitId as uuid) is null or p.org_unit_id = cast(:orgUnitId as uuid)) and p.status = :status and (cast(:search as varchar) is null or p.name ilike '%' || cast(:search as varchar) || '%' or p.emp_no ilike '%' || cast(:search as varchar) || '%')";
        String itemsSql =
                scopeFilter.allOrganizations()
                        ? "select id, emp_no, name, person_type, org_unit_id, specialty_codes, mobile_enc, photo_file_id, signature_sample_file_id, status, left_date, remark, version from sys.org_person p where (cast(:orgUnitId as uuid) is null or p.org_unit_id = cast(:orgUnitId as uuid)) and p.status = :status and (cast(:search as varchar) is null or p.name ilike '%' || cast(:search as varchar) || '%' or p.emp_no ilike '%' || cast(:search as varchar) || '%') order by p.emp_no, p.id limit :pageSize offset :offset"
                        : "select id, emp_no, name, person_type, org_unit_id, specialty_codes, mobile_enc, photo_file_id, signature_sample_file_id, status, left_date, remark, version from sys.org_person p where p.org_unit_id in (:orgIds) and (cast(:orgUnitId as uuid) is null or p.org_unit_id = cast(:orgUnitId as uuid)) and p.status = :status and (cast(:search as varchar) is null or p.name ilike '%' || cast(:search as varchar) || '%' or p.emp_no ilike '%' || cast(:search as varchar) || '%') order by p.emp_no, p.id limit :pageSize offset :offset";
        if (!scopeFilter.allOrganizations()) {
            parameters.addValue("orgIds", scopeFilter.orgIds());
        }
        Long total = namedJdbcTemplate.queryForObject(countSql, parameters, Long.class);
        long offset = (long) (page.page() - 1) * page.size();
        parameters.addValue("pageSize", page.size()).addValue("offset", offset);
        List<PersonView> items = namedJdbcTemplate.query(itemsSql, parameters, this::personView);
        return new PageResult<>(items, total == null ? 0 : total, page.page(), page.size());
    }

    @Transactional(readOnly = true)
    @DataScope(docType = "ORG_PERSON")
    public PersonView person(UUID id, ScopeFilter scopeFilter) {
        if (!scopeFilter.allOrganizations() && scopeFilter.orgIds().isEmpty()) {
            throw new BizException(OrgErrors.PERSON_NOT_FOUND);
        }
        String scopedSql =
                scopeFilter.allOrganizations()
                        ? "select id, emp_no, name, person_type, org_unit_id, specialty_codes, mobile_enc, photo_file_id, signature_sample_file_id, status, left_date, remark, version from sys.org_person where id = :id"
                        : "select id, emp_no, name, person_type, org_unit_id, specialty_codes, mobile_enc, photo_file_id, signature_sample_file_id, status, left_date, remark, version from sys.org_person where id = :id and org_unit_id in (:orgIds)";
        MapSqlParameterSource parameters = new MapSqlParameterSource("id", id);
        if (!scopeFilter.allOrganizations()) {
            parameters.addValue("orgIds", scopeFilter.orgIds());
        }
        return namedJdbcTemplate.query(scopedSql, parameters, this::personView).stream()
                .findFirst()
                .orElseThrow(() -> new BizException(OrgErrors.PERSON_NOT_FOUND));
    }

    @Transactional(readOnly = true)
    @DataScope(docType = "ORG_PERSON")
    public Optional<PersonView> findByEmployeeNo(String employeeNo, ScopeFilter scopeFilter) {
        String normalized = employeeNo == null ? "" : employeeNo.strip();
        if (normalized.isEmpty()
                || !scopeFilter.allOrganizations() && scopeFilter.orgIds().isEmpty()) {
            return Optional.empty();
        }
        String sql =
                scopeFilter.allOrganizations()
                        ? "select id, emp_no, name, person_type, org_unit_id, specialty_codes, mobile_enc, photo_file_id, signature_sample_file_id, status, left_date, remark, version from sys.org_person where emp_no = :employeeNo"
                        : "select id, emp_no, name, person_type, org_unit_id, specialty_codes, mobile_enc, photo_file_id, signature_sample_file_id, status, left_date, remark, version from sys.org_person where emp_no = :employeeNo and org_unit_id in (:orgIds)";
        MapSqlParameterSource parameters = new MapSqlParameterSource("employeeNo", normalized);
        if (!scopeFilter.allOrganizations()) {
            parameters.addValue("orgIds", scopeFilter.orgIds());
        }
        return namedJdbcTemplate.query(sql, parameters, this::personView).stream().findFirst();
    }

    private PersonView findPerson(UUID id) {
        return jdbcTemplate
                .query(
                        "select id, emp_no, name, person_type, org_unit_id, specialty_codes, mobile_enc, photo_file_id, signature_sample_file_id, status, left_date, remark, version from sys.org_person where id = ?",
                        this::personView,
                        id)
                .stream()
                .findFirst()
                .orElseThrow(() -> new BizException(OrgErrors.PERSON_NOT_FOUND));
    }

    @Transactional
    @DataScope(docType = "ORG_PERSON", writeAccess = true)
    public PersonView createPerson(PersonCommand command, ScopeFilter scopeFilter) {
        requireWriteScope(scopeFilter, command.orgUnitId());
        validatePerson(command.personType(), command.orgUnitId());
        UUID id = ids.newId();
        OffsetDateTime now = OffsetDateTime.now(clock);
        Actor actor = currentActor();
        SensitiveFieldApi.ProtectedValue mobile = protectMobile(command.mobile());
        try {
            jdbcTemplate.update(
                    connection -> {
                        PreparedStatement statement =
                                connection.prepareStatement(
                                        "insert into sys.org_person (id, created_at, created_by, updated_at, updated_by, version, emp_no, name, person_type, org_unit_id, specialty_codes, mobile_enc, mobile_hash, photo_file_id, signature_sample_file_id, remark) values (?, ?, ?, ?, ?, 0, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)");
                        statement.setObject(1, id);
                        statement.setObject(2, now);
                        statement.setObject(3, actor.id());
                        statement.setObject(4, now);
                        statement.setObject(5, actor.id());
                        statement.setString(6, command.empNo().strip());
                        statement.setString(7, command.name().strip());
                        statement.setString(8, command.personType());
                        statement.setObject(9, command.orgUnitId());
                        setVarcharArray(connection, statement, 10, command.specialtyCodes());
                        statement.setString(11, mobile == null ? null : mobile.encrypted());
                        statement.setString(12, mobile == null ? null : mobile.hash());
                        statement.setObject(13, command.photoFileId());
                        statement.setObject(14, command.signatureSampleFileId());
                        statement.setString(15, trim(command.remark()));
                        return statement;
                    });
        } catch (DuplicateKeyException exception) {
            throw new BizException(OrgErrors.EMPLOYEE_NUMBER_DUPLICATE);
        }
        bindPersonAttachments(id, command.photoFileId(), command.signatureSampleFileId(), false);
        audit(
                "org.person.create",
                "新建人员档案",
                id,
                Map.of("orgUnitId", command.orgUnitId(), "mobileProvided", mobile != null),
                actor);
        eventPublisher.publishEvent(new OrgAccessDataChanged(id, now));
        return findPerson(id);
    }

    @Transactional
    @DataScope(docType = "ORG_PERSON", writeAccess = true)
    public PersonView updatePerson(UUID id, PersonUpdateCommand command, ScopeFilter scopeFilter) {
        return updatePerson(id, command, scopeFilter, false);
    }

    @Transactional
    @DataScope(docType = "ORG_PERSON", writeAccess = true)
    public PersonView updatePersonFromImport(
            UUID id, PersonUpdateCommand command, ScopeFilter scopeFilter) {
        return updatePerson(id, command, scopeFilter, true);
    }

    private PersonView updatePerson(
            UUID id,
            PersonUpdateCommand command,
            ScopeFilter scopeFilter,
            boolean preserveBlankMobile) {
        PersonState current = lockPerson(id, scopeFilter);
        if (current.version() != command.version()) {
            throw new BizException(OrgErrors.STALE_VERSION);
        }
        if (!"ACTIVE".equals(current.status())) {
            throw new BizException(OrgErrors.PERSON_LEFT);
        }
        validatePerson(command.personType(), command.orgUnitId());
        requireWriteScope(scopeFilter, command.orgUnitId());
        SensitiveFieldApi.ProtectedValue mobile = protectMobile(command.mobile());
        boolean preserveCurrentMobile = preserveBlankMobile && mobile == null;
        OffsetDateTime now = OffsetDateTime.now(clock);
        Actor actor = currentActor();
        int updated;
        try {
            updated =
                    jdbcTemplate.update(
                            connection -> {
                                PreparedStatement statement =
                                        connection.prepareStatement(
                                                "update sys.org_person set emp_no = ?, name = ?, person_type = ?, org_unit_id = ?, specialty_codes = ?, mobile_enc = case when ? then mobile_enc else ? end, mobile_hash = case when ? then mobile_hash else ? end, photo_file_id = ?, signature_sample_file_id = ?, remark = ?, updated_at = ?, updated_by = ?, version = version + 1 where id = ? and version = ? and status = 'ACTIVE'");
                                statement.setString(1, command.empNo().strip());
                                statement.setString(2, command.name().strip());
                                statement.setString(3, command.personType());
                                statement.setObject(4, command.orgUnitId());
                                setVarcharArray(connection, statement, 5, command.specialtyCodes());
                                statement.setBoolean(6, preserveCurrentMobile);
                                statement.setString(7, mobile == null ? null : mobile.encrypted());
                                statement.setBoolean(8, preserveCurrentMobile);
                                statement.setString(9, mobile == null ? null : mobile.hash());
                                statement.setObject(10, command.photoFileId());
                                statement.setObject(11, command.signatureSampleFileId());
                                statement.setString(12, trim(command.remark()));
                                statement.setObject(13, now);
                                statement.setObject(14, actor.id());
                                statement.setObject(15, id);
                                statement.setLong(16, command.version());
                                return statement;
                            });
        } catch (DuplicateKeyException exception) {
            throw new BizException(OrgErrors.EMPLOYEE_NUMBER_DUPLICATE);
        }
        requireUpdated(updated);
        bindPersonAttachments(id, command.photoFileId(), command.signatureSampleFileId(), true);
        audit(
                "org.person.update",
                "修改人员档案",
                id,
                Map.of("orgUnitId", command.orgUnitId(), "mobileProvided", mobile != null),
                actor);
        eventPublisher.publishEvent(new OrgAccessDataChanged(id, now));
        return findPerson(id);
    }

    @Transactional(readOnly = true)
    @DataScope(docType = "ORG_PERSON")
    public List<PersonOption> options(PersonOptionFilter filter, ScopeFilter scopeFilter) {
        LocalDate onDate = filter.onDate() == null ? today() : filter.onDate();
        if (!scopeFilter.allOrganizations() && scopeFilter.orgIds().isEmpty()) {
            return List.of();
        }
        String sql =
                scopeFilter.allOrganizations()
                        ? "select p.id, p.name, p.org_unit_id, p.status from sys.org_person p where p.status = 'ACTIVE' and (cast(? as uuid) is null or p.org_unit_id = cast(? as uuid)) and (?::varchar is null or exists (select 1 from sys.org_person_post pp join sys.org_post post on post.id = pp.post_id where pp.person_id = p.id and post.enabled = true and post.duty_code = ?::varchar and pp.start_date <= ? and (pp.end_date is null or pp.end_date >= ?))) order by p.name, p.id"
                        : "select p.id, p.name, p.org_unit_id, p.status from sys.org_person p where p.status = 'ACTIVE' and p.org_unit_id = any(?::uuid[]) and (cast(? as uuid) is null or p.org_unit_id = cast(? as uuid)) and (?::varchar is null or exists (select 1 from sys.org_person_post pp join sys.org_post post on post.id = pp.post_id where pp.person_id = p.id and post.enabled = true and post.duty_code = ?::varchar and pp.start_date <= ? and (pp.end_date is null or pp.end_date >= ?))) order by p.name, p.id";
        List<PersonRef> candidates = queryPersonOptions(sql, filter, onDate, scopeFilter);
        List<PersonOption> result = new ArrayList<>();
        for (PersonRef person : candidates) {
            if (filter.qualificationTypeCode() != null
                    && !qualificationApi.isValid(
                            person.id(),
                            filter.qualificationTypeCode(),
                            onDate,
                            filter.locationId(),
                            filter.specialtyCode())) {
                continue;
            }
            result.add(new PersonOption(person.id(), person.name(), person.orgUnitId()));
        }
        return List.copyOf(result);
    }

    private void validatePerson(String personType, UUID orgUnitId) {
        if (!"EMPLOYEE".equals(personType) && !"RESIDENT".equals(personType)) {
            throw new BizException(OrgErrors.INVALID_PERSON_TYPE);
        }
        Boolean activeUnit =
                jdbcTemplate.queryForObject(
                        "select exists (select 1 from sys.org_unit where id = ? and status = 'ACTIVE')",
                        Boolean.class,
                        orgUnitId);
        if (!Boolean.TRUE.equals(activeUnit)) {
            throw new BizException(OrgErrors.UNIT_PARENT_INVALID);
        }
    }

    private SensitiveFieldApi.ProtectedValue protectMobile(String mobile) {
        if (mobile == null || mobile.isBlank()) {
            return null;
        }
        try {
            return cipher.protect(mobile);
        } catch (IllegalStateException exception) {
            throw new BizException(OrgErrors.SENSITIVE_DATA_KEY_UNAVAILABLE);
        }
    }

    private PersonView personView(java.sql.ResultSet rs, int rowNum) throws SQLException {
        String mobileMasked = null;
        String encryptedMobile = rs.getString("mobile_enc");
        if (encryptedMobile != null) {
            try {
                mobileMasked = cipher.mask(cipher.decrypt(encryptedMobile));
            } catch (IllegalStateException exception) {
                throw new BizException(OrgErrors.SENSITIVE_DATA_KEY_UNAVAILABLE);
            }
        }
        return new PersonView(
                rs.getObject("id", UUID.class),
                rs.getString("emp_no"),
                rs.getString("name"),
                rs.getString("person_type"),
                rs.getObject("org_unit_id", UUID.class),
                stringList(rs.getArray("specialty_codes")),
                mobileMasked,
                rs.getObject("photo_file_id", UUID.class),
                rs.getObject("signature_sample_file_id", UUID.class),
                rs.getString("status"),
                rs.getObject("left_date", LocalDate.class),
                rs.getString("remark"),
                rs.getLong("version"));
    }

    private List<String> stringList(Array value) throws SQLException {
        if (value == null) {
            return List.of();
        }
        try {
            Object[] values = (Object[]) value.getArray();
            return Arrays.stream(values).map(Object::toString).toList();
        } finally {
            value.free();
        }
    }

    private void setVarcharArray(
            java.sql.Connection connection,
            PreparedStatement statement,
            int index,
            List<String> values)
            throws SQLException {
        if (values == null || values.isEmpty()) {
            statement.setNull(index, Types.ARRAY);
            return;
        }
        statement.setArray(index, connection.createArrayOf("varchar", values.toArray()));
    }

    private PersonState lockPerson(UUID id, ScopeFilter scopeFilter) {
        if (!scopeFilter.allOrganizations() && scopeFilter.orgIds().isEmpty()) {
            throw new BizException(OrgErrors.PERSON_NOT_FOUND);
        }
        String sql =
                scopeFilter.allOrganizations()
                        ? "select id, status, version, org_unit_id from sys.org_person where id = :id for update"
                        : "select id, status, version, org_unit_id from sys.org_person where id = :id and org_unit_id in (:orgIds) for update";
        MapSqlParameterSource parameters = new MapSqlParameterSource("id", id);
        if (!scopeFilter.allOrganizations()) {
            parameters.addValue("orgIds", scopeFilter.orgIds());
        }
        return namedJdbcTemplate
                .query(
                        sql,
                        parameters,
                        (rs, rowNum) ->
                                new PersonState(
                                        rs.getObject("id", UUID.class),
                                        rs.getString("status"),
                                        rs.getLong("version")))
                .stream()
                .findFirst()
                .orElseThrow(() -> new BizException(OrgErrors.PERSON_NOT_FOUND));
    }

    private List<PersonRef> queryPersonOptions(
            String sql, PersonOptionFilter filter, LocalDate onDate, ScopeFilter scopeFilter) {
        if (scopeFilter.allOrganizations()) {
            return jdbcTemplate.query(
                    sql,
                    (rs, rowNum) ->
                            new PersonRef(
                                    rs.getObject("id", UUID.class),
                                    rs.getString("name"),
                                    rs.getObject("org_unit_id", UUID.class),
                                    rs.getString("status")),
                    filter.orgUnitId(),
                    filter.orgUnitId(),
                    filter.dutyCode(),
                    filter.dutyCode(),
                    onDate,
                    onDate);
        }
        return jdbcTemplate.query(
                connection -> {
                    PreparedStatement statement = connection.prepareStatement(sql);
                    statement.setArray(
                            1, connection.createArrayOf("uuid", scopeFilter.orgIds().toArray()));
                    statement.setObject(2, filter.orgUnitId());
                    statement.setObject(3, filter.orgUnitId());
                    statement.setString(4, filter.dutyCode());
                    statement.setString(5, filter.dutyCode());
                    statement.setObject(6, onDate);
                    statement.setObject(7, onDate);
                    return statement;
                },
                (rs, rowNum) ->
                        new PersonRef(
                                rs.getObject("id", UUID.class),
                                rs.getString("name"),
                                rs.getObject("org_unit_id", UUID.class),
                                rs.getString("status")));
    }

    private void requireWriteScope(ScopeFilter scopeFilter, UUID orgUnitId) {
        if (!scopeFilter.includes(orgUnitId)) {
            throw new BizException(OrgErrors.PERSON_NOT_FOUND);
        }
    }

    private void bindPersonAttachments(
            UUID personId, UUID photoFileId, UUID signatureSampleFileId, boolean replaceEmpty) {
        if (!replaceEmpty && photoFileId == null && signatureSampleFileId == null) {
            return;
        }
        OrgPersonAttachmentPort port = attachmentProvider.getIfAvailable();
        if (port == null) {
            throw new BizException(OrgErrors.PERSON_ATTACHMENT_UNAVAILABLE);
        }
        port.replace(personId, photoFileId, signatureSampleFileId);
    }

    private LocalDate today() {
        return LocalDate.ofInstant(clock.instant(), ZoneId.of("Asia/Shanghai"));
    }

    private String trim(String value) {
        return value == null || value.isBlank() ? null : value.strip();
    }

    private void requireUpdated(int updated) {
        if (updated != 1) {
            throw new BizException(OrgErrors.STALE_VERSION);
        }
    }

    private void audit(String action, String summary, UUID id, Object detail, Actor actor) {
        auditApi.log(
                new AuditCommand(
                        "BUSINESS",
                        action,
                        "org",
                        "ORG_PERSON",
                        id,
                        actor.id(),
                        actor.name(),
                        summary,
                        detail));
    }

    private Actor currentActor() {
        Authentication authentication = SecurityContextHolder.getContext().getAuthentication();
        if (authentication != null && authentication.getPrincipal() instanceof UserPrincipal user) {
            return new Actor(user.userId(), user.getUsername());
        }
        return new Actor(null, null);
    }

    public record PersonCommand(
            String empNo,
            String name,
            String personType,
            UUID orgUnitId,
            List<String> specialtyCodes,
            String mobile,
            UUID photoFileId,
            UUID signatureSampleFileId,
            String remark) {}

    public record PersonUpdateCommand(
            long version,
            String empNo,
            String name,
            String personType,
            UUID orgUnitId,
            List<String> specialtyCodes,
            String mobile,
            UUID photoFileId,
            UUID signatureSampleFileId,
            String remark) {}

    public record PersonView(
            UUID id,
            String empNo,
            String name,
            String personType,
            UUID orgUnitId,
            List<String> specialtyCodes,
            String mobileMasked,
            UUID photoFileId,
            UUID signatureSampleFileId,
            String status,
            LocalDate leftDate,
            String remark,
            long version) {
        public PersonView {
            specialtyCodes = List.copyOf(specialtyCodes);
        }
    }

    public record PersonOptionFilter(
            UUID orgUnitId,
            String dutyCode,
            String qualificationTypeCode,
            UUID locationId,
            String specialtyCode,
            LocalDate onDate) {}

    public record PersonOption(UUID id, String name, UUID orgUnitId) {}

    private record PersonState(UUID id, String status, long version) {}

    private record Actor(UUID id, String name) {}
}
