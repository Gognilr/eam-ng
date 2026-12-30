package com.plant.eam.org.app;

import com.plant.eam.audit.api.AuditApi;
import com.plant.eam.audit.api.AuditCommand;
import com.plant.eam.common.CommonErrors;
import com.plant.eam.common.Ids;
import com.plant.eam.common.api.BizException;
import com.plant.eam.common.security.DataScope;
import com.plant.eam.common.security.ScopeFilter;
import com.plant.eam.common.security.UserPrincipal;
import com.plant.eam.org.domain.OrgErrors;
import com.plant.eam.org.spi.OrgQualificationAttachmentPort;
import com.plant.eam.org.spi.OrgQualificationLocationAccess;
import java.sql.Array;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.SQLException;
import java.sql.Types;
import java.time.Clock;
import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.time.ZoneId;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.namedparam.MapSqlParameterSource;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
public class OrgQualificationService implements com.plant.eam.org.api.CertificateTypeApi {
    @Override
    @Transactional(readOnly = true)
    public List<Type> certificates() {
        return types(false).stream()
                .filter(row -> "CERT".equals(row.category()))
                .map(
                        row ->
                                new Type(
                                        row.code(),
                                        row.name(),
                                        row.remindDays(),
                                        row.requiresAttachment()))
                .toList();
    }

    private final JdbcTemplate jdbcTemplate;
    private final NamedParameterJdbcTemplate namedJdbcTemplate;
    private final Ids ids;
    private final Clock clock;
    private final AuditApi auditApi;
    private final ObjectProvider<OrgQualificationAttachmentPort> attachmentProvider;
    private final ObjectProvider<OrgQualificationLocationAccess> locationAccess;

    public OrgQualificationService(
            JdbcTemplate jdbcTemplate,
            Ids ids,
            Clock clock,
            AuditApi auditApi,
            ObjectProvider<OrgQualificationAttachmentPort> attachmentProvider,
            ObjectProvider<OrgQualificationLocationAccess> locationAccess) {
        this.jdbcTemplate = jdbcTemplate;
        this.namedJdbcTemplate = new NamedParameterJdbcTemplate(jdbcTemplate);
        this.ids = ids;
        this.clock = clock;
        this.auditApi = auditApi;
        this.attachmentProvider = attachmentProvider;
        this.locationAccess = locationAccess;
    }

    @Transactional(readOnly = true)
    public List<QualificationTypeView> types(boolean includeDisabled) {
        return jdbcTemplate.query(
                "select id, code, name, category, scope_kind, default_valid_months, remind_days, requires_attachment, description, enabled, version from sys.org_qualification_type where (? = true or enabled = true) order by category, code",
                (rs, rowNum) ->
                        new QualificationTypeView(
                                rs.getObject("id", UUID.class),
                                rs.getString("code"),
                                rs.getString("name"),
                                rs.getString("category"),
                                rs.getString("scope_kind"),
                                (Integer) rs.getObject("default_valid_months"),
                                rs.getInt("remind_days"),
                                rs.getBoolean("requires_attachment"),
                                rs.getString("description"),
                                rs.getBoolean("enabled"),
                                rs.getLong("version")),
                includeDisabled);
    }

    @Transactional
    public QualificationTypeView createType(QualificationTypeCommand command) {
        UUID id = ids.newId();
        OffsetDateTime now = OffsetDateTime.now(clock);
        Actor actor = currentActor();
        try {
            jdbcTemplate.update(
                    "insert into sys.org_qualification_type (id, created_at, created_by, updated_at, updated_by, version, code, name, category, scope_kind, default_valid_months, remind_days, requires_attachment, description, enabled) values (?, ?, ?, ?, ?, 0, ?, ?, ?, ?, ?, ?, ?, ?, ?)",
                    id,
                    now,
                    actor.id(),
                    now,
                    actor.id(),
                    command.code(),
                    command.name().strip(),
                    command.category(),
                    command.scopeKind(),
                    command.defaultValidMonths(),
                    command.remindDays(),
                    command.requiresAttachment(),
                    trim(command.description()),
                    command.enabled());
        } catch (org.springframework.dao.DuplicateKeyException exception) {
            throw new BizException(OrgErrors.CODE_DUPLICATE);
        }
        audit(
                "org.qualification-type.create",
                "新建资格类型",
                "ORG_QUALIFICATION_TYPE",
                id,
                Map.of("code", command.code()),
                actor);
        return type(id);
    }

    @Transactional
    public QualificationTypeView updateType(
            UUID id, long version, QualificationTypeCommand command) {
        QualificationTypeView current = type(id);
        if (!current.code().equals(command.code())
                && count(
                                "select count(*) from sys.org_person_qualification where qual_type_code = ?",
                                current.code())
                        > 0) {
            throw new BizException(OrgErrors.QUAL_TYPE_IN_USE);
        }
        int updated;
        try {
            updated =
                    jdbcTemplate.update(
                            "update sys.org_qualification_type set code = ?, name = ?, category = ?, scope_kind = ?, default_valid_months = ?, remind_days = ?, requires_attachment = ?, description = ?, enabled = ?, updated_at = ?, updated_by = ?, version = version + 1 where id = ? and version = ?",
                            command.code(),
                            command.name().strip(),
                            command.category(),
                            command.scopeKind(),
                            command.defaultValidMonths(),
                            command.remindDays(),
                            command.requiresAttachment(),
                            trim(command.description()),
                            command.enabled(),
                            OffsetDateTime.now(clock),
                            currentActor().id(),
                            id,
                            version);
        } catch (org.springframework.dao.DuplicateKeyException exception) {
            throw new BizException(OrgErrors.CODE_DUPLICATE);
        }
        requireUpdated(updated);
        audit(
                "org.qualification-type.update",
                "修改资格类型",
                "ORG_QUALIFICATION_TYPE",
                id,
                Map.of("code", command.code()),
                currentActor());
        return type(id);
    }

    @Transactional(readOnly = true)
    @DataScope(docType = "ORG_PERSON_QUAL")
    public List<QualificationView> qualifications(
            UUID personId, String typeCode, String status, ScopeFilter scopeFilter) {
        if (status != null && !List.of("VALID", "EXPIRED", "REVOKED").contains(status)) {
            throw new BizException(OrgErrors.QUALIFICATION_NOT_FOUND);
        }
        if (!scopeFilter.allOrganizations() && scopeFilter.orgIds().isEmpty()) {
            return List.of();
        }
        String sql =
                scopeFilter.allOrganizations()
                        ? "select q.id, q.person_id, q.qual_type_code, q.scope_location_ids, q.scope_specialty_codes, q.cert_no, q.issuer, q.valid_from, q.valid_to, q.status, q.revoked_reason, q.version from sys.org_person_qualification q join sys.org_person p on p.id = q.person_id where (cast(:personId as uuid) is null or q.person_id = cast(:personId as uuid)) and (cast(:typeCode as varchar) is null or q.qual_type_code = cast(:typeCode as varchar)) and (cast(:status as varchar) is null or q.status = cast(:status as varchar)) order by q.person_id, q.qual_type_code, q.valid_from desc, q.id"
                        : "select q.id, q.person_id, q.qual_type_code, q.scope_location_ids, q.scope_specialty_codes, q.cert_no, q.issuer, q.valid_from, q.valid_to, q.status, q.revoked_reason, q.version from sys.org_person_qualification q join sys.org_person p on p.id = q.person_id where p.org_unit_id in (:orgIds) and (cast(:personId as uuid) is null or q.person_id = cast(:personId as uuid)) and (cast(:typeCode as varchar) is null or q.qual_type_code = cast(:typeCode as varchar)) and (cast(:status as varchar) is null or q.status = cast(:status as varchar)) order by q.person_id, q.qual_type_code, q.valid_from desc, q.id";
        MapSqlParameterSource parameters =
                new MapSqlParameterSource("personId", personId)
                        .addValue("typeCode", typeCode)
                        .addValue("status", status);
        if (!scopeFilter.allOrganizations()) {
            parameters.addValue("orgIds", scopeFilter.orgIds());
        }
        var rows = namedJdbcTemplate.query(sql, parameters, (rs, rowNum) -> qualificationView(rs));
        var visible =
                readable(
                        rows.stream()
                                .flatMap(row -> row.locationIds().stream())
                                .distinct()
                                .toList());
        return rows.stream().filter(row -> visible.containsAll(row.locationIds())).toList();
    }

    // Q-668：不可维护时返回空 Optional，不能把不可见的已有授权当成可新增。
    @Transactional(readOnly = true)
    @DataScope(docType = "ORG_PERSON_QUAL", writeAccess = true)
    public Optional<List<QualificationImportState>> importMatches(
            UUID personId, String typeCode, LocalDate validFrom, ScopeFilter scopeFilter) {
        if (!scopeFilter.allOrganizations() && scopeFilter.orgIds().isEmpty()) {
            return Optional.empty();
        }
        String sql =
                scopeFilter.allOrganizations()
                        ? "select q.id, q.status, q.version, q.scope_location_ids from sys.org_person p left join sys.org_person_qualification q on p.id=q.person_id and q.qual_type_code=:typeCode and q.valid_from=:validFrom where p.id=:personId order by q.id"
                        : "select q.id, q.status, q.version, q.scope_location_ids from sys.org_person p left join sys.org_person_qualification q on p.id=q.person_id and q.qual_type_code=:typeCode and q.valid_from=:validFrom where p.id=:personId and p.org_unit_id in (:orgIds) order by q.id";
        MapSqlParameterSource parameters =
                new MapSqlParameterSource("personId", personId)
                        .addValue("typeCode", typeCode)
                        .addValue("validFrom", validFrom);
        if (!scopeFilter.allOrganizations()) {
            parameters.addValue("orgIds", scopeFilter.orgIds());
        }
        record Match(QualificationImportState state, List<UUID> locations) {}
        var rows =
                namedJdbcTemplate.query(
                        sql,
                        parameters,
                        (rs, rowNum) ->
                                new Match(
                                        new QualificationImportState(
                                                rs.getObject("id", UUID.class),
                                                rs.getString("status"),
                                                rs.getLong("version")),
                                        uuidList(rs.getArray("scope_location_ids"))));
        var ids = rows.stream().flatMap(row -> row.locations().stream()).distinct().toList();
        if (rows.isEmpty() || !readable(ids).containsAll(ids)) return Optional.empty();
        return Optional.of(
                rows.stream().map(Match::state).filter(row -> row.id() != null).toList());
    }

    @Transactional
    @DataScope(docType = "ORG_PERSON_QUAL", writeAccess = true)
    public QualificationView grant(QualificationCommand command, ScopeFilter scopeFilter) {
        PersonType person = activePerson(command.personId(), scopeFilter);
        QualificationTypeView type = enabledType(command.typeCode());
        ValidatedScope scope =
                validateScope(type.scopeKind(), command.locationIds(), command.specialtyCodes());
        LocalDate validTo = effectiveValidTo(type, command.validFrom(), command.validTo());
        validateDateRange(command.validFrom(), validTo);
        validateLocations(type.scopeKind(), scope.locationIds());

        UUID id = ids.newId();
        OffsetDateTime now = OffsetDateTime.now(clock);
        Actor actor = currentActor();
        String status = isExpired(validTo) ? "EXPIRED" : "VALID";
        jdbcTemplate.update(
                connection -> {
                    PreparedStatement statement =
                            connection.prepareStatement(
                                    "insert into sys.org_person_qualification (id, created_at, created_by, updated_at, updated_by, version, person_id, qual_type_code, scope_location_ids, scope_specialty_codes, cert_no, issuer, valid_from, valid_to, status) values (?, ?, ?, ?, ?, 0, ?, ?, ?, ?, ?, ?, ?, ?, ?)");
                    statement.setObject(1, id);
                    statement.setObject(2, now);
                    statement.setObject(3, actor.id());
                    statement.setObject(4, now);
                    statement.setObject(5, actor.id());
                    statement.setObject(6, command.personId());
                    statement.setString(7, type.code());
                    setUuidArray(connection, statement, 8, scope.locationIds());
                    setVarcharArray(connection, statement, 9, scope.specialtyCodes());
                    statement.setString(10, trim(command.certNo()));
                    statement.setString(11, trim(command.issuer()));
                    statement.setObject(12, command.validFrom());
                    statement.setObject(13, validTo);
                    statement.setString(14, status);
                    return statement;
                });
        attachAndRequireIfConfigured(id, type.requiresAttachment(), command.attachmentFileIds());
        audit(
                "org.qualification.grant",
                "登记人员资格授权",
                "ORG_PERSON_QUALIFICATION",
                id,
                Map.of("personId", person.id(), "typeCode", type.code(), "status", status),
                actor);
        return qualification(id);
    }

    @Transactional
    @DataScope(docType = "ORG_PERSON_QUAL", writeAccess = true)
    public QualificationView updateQualification(
            UUID id, QualificationUpdateCommand command, ScopeFilter scopeFilter) {
        return updateQualification(id, command, scopeFilter, false);
    }

    @Transactional
    @DataScope(docType = "ORG_PERSON_QUAL", writeAccess = true)
    public QualificationView updateQualificationFromImport(
            UUID id, QualificationUpdateCommand command, ScopeFilter scopeFilter) {
        return updateQualification(id, command, scopeFilter, true);
    }

    private QualificationView updateQualification(
            UUID id,
            QualificationUpdateCommand command,
            ScopeFilter scopeFilter,
            boolean preserveBlankIssuer) {
        QualificationView current = lockQualification(id, scopeFilter);
        if (current.version() != command.version()) {
            throw new BizException(OrgErrors.STALE_VERSION);
        }
        if ("REVOKED".equals(current.status())) {
            throw new BizException(OrgErrors.QUALIFICATION_ALREADY_REVOKED);
        }
        activePerson(command.personId(), scopeFilter);
        QualificationTypeView type = enabledType(command.typeCode());
        ValidatedScope scope =
                validateScope(type.scopeKind(), command.locationIds(), command.specialtyCodes());
        LocalDate validTo = effectiveValidTo(type, command.validFrom(), command.validTo());
        validateDateRange(command.validFrom(), validTo);
        validateLocations(type.scopeKind(), scope.locationIds());
        String status = isExpired(validTo) ? "EXPIRED" : "VALID";
        OffsetDateTime now = OffsetDateTime.now(clock);
        Actor actor = currentActor();
        jdbcTemplate.update(
                connection -> {
                    PreparedStatement statement =
                            connection.prepareStatement(
                                    "update sys.org_person_qualification set person_id = ?, qual_type_code = ?, scope_location_ids = ?, scope_specialty_codes = ?, cert_no = ?, issuer = case when ? then issuer else ? end, valid_from = ?, valid_to = ?, status = ?, revoked_reason = null, updated_at = ?, updated_by = ?, version = version + 1 where id = ? and version = ?");
                    statement.setObject(1, command.personId());
                    statement.setString(2, type.code());
                    setUuidArray(connection, statement, 3, scope.locationIds());
                    setVarcharArray(connection, statement, 4, scope.specialtyCodes());
                    statement.setString(5, trim(command.certNo()));
                    statement.setBoolean(6, preserveBlankIssuer && command.issuer() == null);
                    statement.setString(7, trim(command.issuer()));
                    statement.setObject(8, command.validFrom());
                    statement.setObject(9, validTo);
                    statement.setString(10, status);
                    statement.setObject(11, now);
                    statement.setObject(12, actor.id());
                    statement.setObject(13, id);
                    statement.setLong(14, command.version());
                    return statement;
                });
        attachAndRequireIfConfigured(id, type.requiresAttachment(), command.attachmentFileIds());
        audit(
                "org.qualification.update",
                "修改人员资格授权",
                "ORG_PERSON_QUALIFICATION",
                id,
                Map.of("personId", command.personId(), "typeCode", type.code(), "status", status),
                actor);
        return qualification(id);
    }

    @Transactional
    @DataScope(docType = "ORG_PERSON_QUAL", writeAccess = true)
    public void revoke(UUID id, long version, String reason, ScopeFilter scopeFilter) {
        QualificationView current = lockQualification(id, scopeFilter);
        if (current.version() != version) {
            throw new BizException(OrgErrors.STALE_VERSION);
        }
        if ("REVOKED".equals(current.status())) {
            throw new BizException(OrgErrors.QUALIFICATION_ALREADY_REVOKED);
        }
        Actor actor = currentActor();
        int updated =
                jdbcTemplate.update(
                        "update sys.org_person_qualification set status = 'REVOKED', revoked_reason = ?, updated_at = ?, updated_by = ?, version = version + 1 where id = ? and version = ? and status <> 'REVOKED'",
                        trim(reason),
                        OffsetDateTime.now(clock),
                        actor.id(),
                        id,
                        version);
        requireUpdated(updated);
        audit(
                "org.qualification.revoke",
                "撤销人员资格授权",
                "ORG_PERSON_QUALIFICATION",
                id,
                Map.of("reasonProvided", reason != null && !reason.isBlank()),
                actor);
    }

    private void attachAndRequireIfConfigured(
            UUID qualificationId, boolean required, List<UUID> fileIds) {
        List<UUID> attachments = fileIds == null ? List.of() : fileIds.stream().distinct().toList();
        if (!attachments.isEmpty()) {
            OrgQualificationAttachmentPort port = attachmentProvider.getIfAvailable();
            if (port == null) {
                throw new BizException(OrgErrors.QUAL_ATTACHMENT_UNAVAILABLE);
            }
            port.attach(qualificationId, attachments);
        }
        if (required) {
            OrgQualificationAttachmentPort port = attachmentProvider.getIfAvailable();
            if (port == null) {
                throw new BizException(OrgErrors.QUAL_ATTACHMENT_UNAVAILABLE);
            }
            if (!port.hasAttachment(qualificationId)) {
                throw new BizException(OrgErrors.REQUIRED_ATTACHMENT_MISSING);
            }
        }
    }

    private void validateLocations(String scopeKind, List<UUID> locationIds) {
        if (!"LOCATION".equals(scopeKind)) return;
        var access = locationAccess.getIfAvailable();
        if (access == null) throw new BizException(OrgErrors.QUAL_LOCATION_CHECK_UNAVAILABLE);
        if (!access.lockReadableLocations(locationIds, true))
            throw new BizException(CommonErrors.NOT_FOUND);
    }

    private Set<UUID> readable(List<UUID> ids) {
        if (ids.isEmpty()) return Set.of();
        var access = locationAccess.getIfAvailable();
        return access == null ? Set.of() : access.readableLocations(ids);
    }

    private boolean lockExistingLocations(QualificationView row) {
        if (row.locationIds().isEmpty()) return true;
        var access = locationAccess.getIfAvailable();
        return access != null && access.lockReadableLocations(row.locationIds(), false);
    }

    private ValidatedScope validateScope(
            String scopeKind, List<UUID> locations, List<String> specialties) {
        List<UUID> locationIds =
                locations == null ? List.of() : locations.stream().distinct().toList();
        List<String> specialtyCodes =
                specialties == null ? List.of() : specialties.stream().distinct().toList();
        boolean valid =
                switch (scopeKind) {
                    case "NONE" -> locationIds.isEmpty() && specialtyCodes.isEmpty();
                    case "LOCATION" -> !locationIds.isEmpty() && specialtyCodes.isEmpty();
                    case "SPECIALTY" -> locationIds.isEmpty() && !specialtyCodes.isEmpty();
                    default -> false;
                };
        if (!valid) {
            throw new BizException(OrgErrors.QUALIFICATION_SCOPE_INVALID);
        }
        return new ValidatedScope(
                locationIds.isEmpty() ? null : locationIds,
                specialtyCodes.isEmpty() ? null : specialtyCodes);
    }

    private LocalDate effectiveValidTo(
            QualificationTypeView type, LocalDate validFrom, LocalDate providedValidTo) {
        if (providedValidTo != null || type.defaultValidMonths() == null) {
            return providedValidTo;
        }
        // 规格：09 第 5 节，资格类型可提供默认有效期；导入的证书日期仍以明确日期为准。
        return validFrom.plusMonths(type.defaultValidMonths());
    }

    private void validateDateRange(LocalDate from, LocalDate to) {
        if (to != null && to.isBefore(from)) {
            throw new BizException(OrgErrors.DATE_RANGE_INVALID);
        }
    }

    private boolean isExpired(LocalDate validTo) {
        return validTo != null && validTo.isBefore(today());
    }

    private PersonType activePerson(UUID personId, ScopeFilter scopeFilter) {
        if (!scopeFilter.allOrganizations() && scopeFilter.orgIds().isEmpty()) {
            throw new BizException(OrgErrors.PERSON_NOT_FOUND);
        }
        String sql =
                scopeFilter.allOrganizations()
                        ? "select id, org_unit_id, status from sys.org_person where id = :personId for update"
                        : "select id, org_unit_id, status from sys.org_person where id = :personId and org_unit_id in (:orgIds) for update";
        MapSqlParameterSource parameters = new MapSqlParameterSource("personId", personId);
        if (!scopeFilter.allOrganizations()) {
            parameters.addValue("orgIds", scopeFilter.orgIds());
        }
        PersonType person =
                namedJdbcTemplate
                        .query(
                                sql,
                                parameters,
                                (rs, rowNum) ->
                                        new PersonType(
                                                rs.getObject("id", UUID.class),
                                                rs.getObject("org_unit_id", UUID.class),
                                                rs.getString("status")))
                        .stream()
                        .findFirst()
                        .orElseThrow(() -> new BizException(OrgErrors.PERSON_NOT_FOUND));
        if (!"ACTIVE".equals(person.status())) {
            throw new BizException(OrgErrors.PERSON_LEFT);
        }
        return person;
    }

    private QualificationTypeView enabledType(String code) {
        return jdbcTemplate
                .query(
                        "select id, code, name, category, scope_kind, default_valid_months, remind_days, requires_attachment, description, enabled, version from sys.org_qualification_type where code = ? and enabled = true",
                        (rs, rowNum) -> typeRow(rs),
                        code)
                .stream()
                .findFirst()
                .orElseThrow(() -> new BizException(OrgErrors.QUALIFICATION_TYPE_NOT_FOUND));
    }

    private QualificationTypeView type(UUID id) {
        return jdbcTemplate
                .query(
                        "select id, code, name, category, scope_kind, default_valid_months, remind_days, requires_attachment, description, enabled, version from sys.org_qualification_type where id = ?",
                        (rs, rowNum) -> typeRow(rs),
                        id)
                .stream()
                .findFirst()
                .orElseThrow(() -> new BizException(OrgErrors.QUALIFICATION_TYPE_NOT_FOUND));
    }

    private QualificationTypeView typeRow(java.sql.ResultSet rs) throws SQLException {
        return new QualificationTypeView(
                rs.getObject("id", UUID.class),
                rs.getString("code"),
                rs.getString("name"),
                rs.getString("category"),
                rs.getString("scope_kind"),
                (Integer) rs.getObject("default_valid_months"),
                rs.getInt("remind_days"),
                rs.getBoolean("requires_attachment"),
                rs.getString("description"),
                rs.getBoolean("enabled"),
                rs.getLong("version"));
    }

    private QualificationView qualification(UUID id) {
        return jdbcTemplate
                .query(
                        "select id, person_id, qual_type_code, scope_location_ids, scope_specialty_codes, cert_no, issuer, valid_from, valid_to, status, revoked_reason, version from sys.org_person_qualification where id = ?",
                        (rs, rowNum) -> qualificationView(rs),
                        id)
                .stream()
                .findFirst()
                .filter(row -> readable(row.locationIds()).containsAll(row.locationIds()))
                .orElseThrow(() -> new BizException(OrgErrors.QUALIFICATION_NOT_FOUND));
    }

    private QualificationView lockQualification(UUID id, ScopeFilter scopeFilter) {
        if (!scopeFilter.allOrganizations() && scopeFilter.orgIds().isEmpty()) {
            throw new BizException(OrgErrors.QUALIFICATION_NOT_FOUND);
        }
        String sql =
                scopeFilter.allOrganizations()
                        ? "select q.id, q.person_id, q.qual_type_code, q.scope_location_ids, q.scope_specialty_codes, q.cert_no, q.issuer, q.valid_from, q.valid_to, q.status, q.revoked_reason, q.version from sys.org_person_qualification q join sys.org_person p on p.id = q.person_id where q.id = :id for update of q, p"
                        : "select q.id, q.person_id, q.qual_type_code, q.scope_location_ids, q.scope_specialty_codes, q.cert_no, q.issuer, q.valid_from, q.valid_to, q.status, q.revoked_reason, q.version from sys.org_person_qualification q join sys.org_person p on p.id = q.person_id where q.id = :id and p.org_unit_id in (:orgIds) for update of q, p";
        MapSqlParameterSource parameters = new MapSqlParameterSource("id", id);
        if (!scopeFilter.allOrganizations()) {
            parameters.addValue("orgIds", scopeFilter.orgIds());
        }
        return namedJdbcTemplate
                .query(sql, parameters, (rs, rowNum) -> qualificationView(rs))
                .stream()
                .findFirst()
                .filter(this::lockExistingLocations)
                .orElseThrow(() -> new BizException(OrgErrors.QUALIFICATION_NOT_FOUND));
    }

    private QualificationView qualificationView(java.sql.ResultSet rs) throws SQLException {
        return new QualificationView(
                rs.getObject("id", UUID.class),
                rs.getObject("person_id", UUID.class),
                rs.getString("qual_type_code"),
                uuidList(rs.getArray("scope_location_ids")),
                stringList(rs.getArray("scope_specialty_codes")),
                rs.getString("cert_no"),
                rs.getString("issuer"),
                rs.getObject("valid_from", LocalDate.class),
                rs.getObject("valid_to", LocalDate.class),
                rs.getString("status"),
                rs.getString("revoked_reason"),
                rs.getLong("version"));
    }

    private List<UUID> uuidList(Array value) throws SQLException {
        if (value == null) {
            return List.of();
        }
        try {
            Object[] values = (Object[]) value.getArray();
            return Arrays.stream(values)
                    .map(
                            item ->
                                    item instanceof UUID uuid
                                            ? uuid
                                            : UUID.fromString(item.toString()))
                    .toList();
        } finally {
            value.free();
        }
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

    private void setUuidArray(
            Connection connection, PreparedStatement statement, int index, List<UUID> values)
            throws SQLException {
        if (values == null || values.isEmpty()) {
            statement.setNull(index, Types.ARRAY);
        } else {
            statement.setArray(index, connection.createArrayOf("uuid", values.toArray()));
        }
    }

    private void setVarcharArray(
            Connection connection, PreparedStatement statement, int index, List<String> values)
            throws SQLException {
        if (values == null || values.isEmpty()) {
            statement.setNull(index, Types.ARRAY);
        } else {
            statement.setArray(index, connection.createArrayOf("varchar", values.toArray()));
        }
    }

    private LocalDate today() {
        return LocalDate.ofInstant(clock.instant(), ZoneId.of("Asia/Shanghai"));
    }

    private long count(String sql, Object value) {
        Long result = jdbcTemplate.queryForObject(sql, Long.class, value);
        return result == null ? 0 : result;
    }

    private void requireUpdated(int updated) {
        if (updated != 1) {
            throw new BizException(OrgErrors.STALE_VERSION);
        }
    }

    private void audit(
            String action, String summary, String docType, UUID id, Object detail, Actor actor) {
        auditApi.log(
                new AuditCommand(
                        "BUSINESS",
                        action,
                        "org",
                        docType,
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

    private String trim(String value) {
        return value == null || value.isBlank() ? null : value.strip();
    }

    public record QualificationTypeCommand(
            String code,
            String name,
            String category,
            String scopeKind,
            Integer defaultValidMonths,
            int remindDays,
            boolean requiresAttachment,
            String description,
            boolean enabled) {}

    public record QualificationTypeView(
            UUID id,
            String code,
            String name,
            String category,
            String scopeKind,
            Integer defaultValidMonths,
            int remindDays,
            boolean requiresAttachment,
            String description,
            boolean enabled,
            long version) {}

    public record QualificationCommand(
            UUID personId,
            String typeCode,
            List<UUID> locationIds,
            List<String> specialtyCodes,
            String certNo,
            String issuer,
            LocalDate validFrom,
            LocalDate validTo,
            List<UUID> attachmentFileIds) {}

    public record QualificationUpdateCommand(
            long version,
            UUID personId,
            String typeCode,
            List<UUID> locationIds,
            List<String> specialtyCodes,
            String certNo,
            String issuer,
            LocalDate validFrom,
            LocalDate validTo,
            List<UUID> attachmentFileIds) {}

    public record QualificationView(
            UUID id,
            UUID personId,
            String typeCode,
            List<UUID> locationIds,
            List<String> specialtyCodes,
            String certNo,
            String issuer,
            LocalDate validFrom,
            LocalDate validTo,
            String status,
            String revokedReason,
            long version) {
        public QualificationView {
            locationIds = List.copyOf(locationIds);
            specialtyCodes = List.copyOf(specialtyCodes);
        }
    }

    public record QualificationImportState(UUID id, String status, long version) {}

    private record ValidatedScope(List<UUID> locationIds, List<String> specialtyCodes) {}

    private record PersonType(UUID id, UUID orgUnitId, String status) {}

    private record Actor(UUID id, String name) {}
}
