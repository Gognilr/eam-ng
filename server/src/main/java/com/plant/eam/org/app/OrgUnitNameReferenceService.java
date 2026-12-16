package com.plant.eam.org.app;

import com.plant.eam.common.security.ScopeFilter;
import com.plant.eam.common.security.UserPrincipal;
import com.plant.eam.org.api.OrgUnitNameReferenceApi;
import com.plant.eam.org.api.OrgUnitVisibleReferenceApi;
import com.plant.eam.org.spi.OrgUnitReferenceAccessGuard;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.stereotype.Service;

/** 先用真实 ORG_UNIT 范围排除不可见项，再经 Q-495 同一访问守卫核验。 */
@Service
public class OrgUnitNameReferenceService implements OrgUnitNameReferenceApi {
    private final JdbcTemplate jdbc;
    private final OrgUnitDocScopeApi documents;
    private final List<OrgUnitReferenceAccessGuard> guards;
    private final OrgUnitVisibleReferenceApi visible;

    public OrgUnitNameReferenceService(
            JdbcTemplate jdbc,
            OrgUnitDocScopeApi documents,
            List<OrgUnitReferenceAccessGuard> guards,
            OrgUnitVisibleReferenceApi visible) {
        this.jdbc = jdbc;
        this.documents = documents;
        this.guards = List.copyOf(guards);
        this.visible = visible;
    }

    @Override
    public Optional<Match> uniqueActive(String name, ScopeFilter read, boolean lock) {
        var auth = SecurityContextHolder.getContext().getAuthentication();
        if (name == null
                || name.isBlank()
                || auth == null
                || !auth.isAuthenticated()
                || !(auth.getPrincipal() instanceof UserPrincipal actor)
                || read == null
                || !documents.docType().equals(read.docType())
                || actor.userId() == null
                || !actor.userId().equals(read.userId())
                || guards.size() != 1) return Optional.empty();
        var match = unique(name);
        if (match.isEmpty()) return Optional.empty();
        UUID id = match.get().id();
        if (documents.scopeOf(id).filter(s -> read.includesDocument(id, s, false)).isEmpty()
                || !actor.userId().equals(guards.getFirst().requireReadable(id)))
            return Optional.empty();
        if (lock && (!id.equals(visible.lockActiveVisible(id)) || !match.equals(unique(name)))) {
            return Optional.empty();
        }
        return match;
    }

    private Optional<Match> unique(String name) {
        var rows =
                jdbc.query(
                        "select id,version from sys.org_unit where name=? and status='ACTIVE' order by id limit 2",
                        (rs, n) -> new Match(rs.getObject("id", UUID.class), rs.getLong("version")),
                        name);
        return rows.size() == 1 ? Optional.of(rows.getFirst()) : Optional.empty();
    }
}
