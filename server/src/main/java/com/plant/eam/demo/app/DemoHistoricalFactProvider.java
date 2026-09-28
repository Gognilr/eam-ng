package com.plant.eam.demo.app;

import com.plant.eam.authz.api.UserScopeApi;
import com.plant.eam.common.security.ScopeFilter;
import com.plant.eam.rule.api.Facts;
import com.plant.eam.rule.api.HistoricalFact;
import com.plant.eam.rule.api.HistoricalFactProvider;
import com.plant.eam.rule.api.HistoryCursor;
import com.plant.eam.rule.api.HistoryPage;
import java.time.OffsetDateTime;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import org.springframework.context.annotation.Profile;
import org.springframework.jdbc.core.namedparam.MapSqlParameterSource;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.stereotype.Component;

/** P5 示例单据的历史事实读取器；按传入用户的当前单据范围查询。 */
@Component
@Profile({"dev", "test"})
public class DemoHistoricalFactProvider implements HistoricalFactProvider {

    private static final String DOC_TYPE = "DEMO_REQ";
    private final NamedParameterJdbcTemplate jdbcTemplate;
    private final UserScopeApi userScopeApi;

    public DemoHistoricalFactProvider(
            NamedParameterJdbcTemplate jdbcTemplate, UserScopeApi userScopeApi) {
        this.jdbcTemplate = jdbcTemplate;
        this.userScopeApi = userScopeApi;
    }

    @Override
    public String docType() {
        return DOC_TYPE;
    }

    @Override
    public Optional<HistoricalFact> load(UUID actorId, UUID docId) {
        ScopeFilter scope = userScopeApi.scopeOf(actorId, DOC_TYPE, false);
        MapSqlParameterSource parameters = scopeParameters(scope).addValue("docId", docId);
        return jdbcTemplate
                .query(
                        """
                                select t.id, t.created_at
                                from demo.demo_request t
                                where t.id = :docId
                                  and (
                                    t.id = any(cast(:participantDocIds as uuid[]))
                                    or exists (
                                        select 1
                                        from jsonb_to_recordset(cast(:scopeGrantsJson as jsonb))
                                            as g(all_organizations boolean, org_ids uuid[], all_specialties boolean,
                                                 specialty_codes varchar[], all_domains boolean, domain_codes varchar[])
                                        where g.all_organizations or t.owner_org_id = any(g.org_ids)
                                    )
                                  )
                                """,
                        parameters,
                        (rs, rowNum) ->
                                new HistoricalFact(
                                        rs.getObject("id", UUID.class),
                                        rs.getObject("created_at", OffsetDateTime.class),
                                        new Facts(Map.of())))
                .stream()
                .findFirst();
    }

    @Override
    public HistoryPage loadRecent(
            UUID actorId, OffsetDateTime since, HistoryCursor cursor, int pageSize) {
        ScopeFilter scope = userScopeApi.scopeOf(actorId, DOC_TYPE, false);
        MapSqlParameterSource parameters =
                scopeParameters(scope)
                        .addValue("since", since)
                        .addValue("cursorCreatedAt", cursor == null ? null : cursor.createdAt())
                        .addValue("cursorDocId", cursor == null ? null : cursor.docId())
                        .addValue("limit", pageSize + 1);
        List<HistoricalFact> loaded =
                jdbcTemplate.query(
                        """
                                select t.id, t.created_at
                                from demo.demo_request t
                                where t.created_at >= :since
                                  and (
                                    cast(:cursorCreatedAt as timestamptz) is null
                                    or (t.created_at, t.id) > (
                                        cast(:cursorCreatedAt as timestamptz), cast(:cursorDocId as uuid)
                                    )
                                  )
                                  and (
                                    t.id = any(cast(:participantDocIds as uuid[]))
                                    or exists (
                                        select 1
                                        from jsonb_to_recordset(cast(:scopeGrantsJson as jsonb))
                                            as g(all_organizations boolean, org_ids uuid[], all_specialties boolean,
                                                 specialty_codes varchar[], all_domains boolean, domain_codes varchar[])
                                        where g.all_organizations or t.owner_org_id = any(g.org_ids)
                                    )
                                  )
                                order by t.created_at, t.id
                                limit :limit
                                """,
                        parameters,
                        (rs, rowNum) ->
                                new HistoricalFact(
                                        rs.getObject("id", UUID.class),
                                        rs.getObject("created_at", OffsetDateTime.class),
                                        new Facts(Map.of())));
        boolean hasMore = loaded.size() > pageSize;
        List<HistoricalFact> page = hasMore ? loaded.subList(0, pageSize) : loaded;
        HistoryCursor next =
                hasMore
                        ? new HistoryCursor(page.getLast().createdAt(), page.getLast().docId())
                        : null;
        return new HistoryPage(page, next);
    }

    private MapSqlParameterSource scopeParameters(ScopeFilter scope) {
        return new MapSqlParameterSource()
                .addValue("participantDocIds", scope.participantDocIdsArray())
                .addValue("scopeGrantsJson", scope.scopeGrantsJson());
    }
}
