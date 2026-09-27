package com.plant.eam.org.app;

import com.plant.eam.org.api.OrgQueryApi;
import com.plant.eam.org.api.PersonRef;
import java.time.Clock;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
@Transactional(readOnly = true)
public class OrgQueryService implements OrgQueryApi {

    private final JdbcTemplate jdbcTemplate;
    private final Clock clock;

    public OrgQueryService(JdbcTemplate jdbcTemplate, Clock clock) {
        this.jdbcTemplate = jdbcTemplate;
        this.clock = clock;
    }

    @Override
    public Optional<PersonRef> person(UUID personId) {
        return jdbcTemplate
                .query(
                        "select id, name, org_unit_id, status from sys.org_person where id = ?",
                        (resultSet, rowNum) ->
                                new PersonRef(
                                        resultSet.getObject("id", UUID.class),
                                        resultSet.getString("name"),
                                        resultSet.getObject("org_unit_id", UUID.class),
                                        resultSet.getString("status")),
                        personId)
                .stream()
                .findFirst();
    }

    @Override
    public List<UUID> currentPostIds(UUID personId) {
        return jdbcTemplate.query(
                "select post_id from sys.org_person_post where person_id = ? and start_date <= ? and (end_date is null or end_date >= ?)",
                (resultSet, rowNum) -> resultSet.getObject(1, UUID.class),
                personId,
                LocalDate.ofInstant(clock.instant(), ZoneId.of("Asia/Shanghai")),
                LocalDate.ofInstant(clock.instant(), ZoneId.of("Asia/Shanghai")));
    }

    @Override
    public List<UUID> currentPostOrgUnitIds(UUID personId) {
        LocalDate today = LocalDate.ofInstant(clock.instant(), ZoneId.of("Asia/Shanghai"));
        return jdbcTemplate.query(
                "select p.org_unit_id from sys.org_person_post pp join sys.org_post p on p.id = pp.post_id where pp.person_id = ? and pp.start_date <= ? and (pp.end_date is null or pp.end_date >= ?) and p.enabled = true",
                (resultSet, rowNum) -> resultSet.getObject(1, UUID.class),
                personId,
                today,
                today);
    }

    @Override
    public Optional<String> unitPath(UUID unitId) {
        return jdbcTemplate
                .query(
                        "select path from sys.org_unit where id = ? and status = 'ACTIVE'",
                        (resultSet, rowNum) -> resultSet.getString(1),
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
                                        "select id from sys.org_unit where status = 'ACTIVE' and path like ?",
                                        (rs, rowNum) -> rs.getObject(1, UUID.class),
                                        rootPath + "%"))
                .orElseGet(List::of);
    }
}
