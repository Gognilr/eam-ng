package com.plant.eam.search.scenario;

import static org.assertj.core.api.Assertions.*;

import com.plant.eam.authz.api.DataScopeChecker;
import com.plant.eam.search.api.SearchDocument;
import com.plant.eam.search.api.SearchGroup;
import com.plant.eam.search.app.SearchService;
import com.plant.eam.search.spi.SearchSourceProvider;
import com.plant.eam.support.*;
import java.time.*;
import java.util.*;
import java.util.concurrent.ConcurrentHashMap;
import org.junit.jupiter.api.*;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.*;
import org.springframework.security.core.context.*;

@DemoIntegrationTest
@Import(AC_SRCH_001_AuthorizedChineseSearchTest.Providers.class)
class AC_SRCH_001_AuthorizedChineseSearchTest extends DemoScenarioSupport {
    @Autowired SearchService search;
    @Autowired ControlledSource source;
    @Autowired Clock clock;

    @Test
    @DisplayName("AC-SRCH-001 中文机械密封检索只返回实时有权且发布的规程/案例；PUBLIC 不绕过提供方，重建停用旧索引；受控框架非真实知识库联调")
    void currentScopeAndPublicationAreAlwaysChecked() throws Exception {
        var users = createDemoUsers();
        var author = login(users.authorUsername(), users.authorPassword());
        UUID regulation = createRequest(users, author),
                caseId = createRequest(users, author),
                unpublished = createRequest(users, author);
        var foreign = createDemoUsers();
        var other = login(foreign.authorUsername(), foreign.authorPassword());
        UUID outside = createRequest(foreign, other);
        source.add(regulation, "机械密封检修规程", users.authorOrgId(), true, clock);
        source.add(caseId, "机械密封故障案例", users.authorOrgId(), true, clock);
        source.add(
                outside,
                "机械密封无权案例",
                jdbcTemplate.queryForObject(
                        "select owner_org_id from demo.demo_request where id=?",
                        UUID.class,
                        outside),
                true,
                clock);
        source.add(unpublished, "机械密封未发布", users.authorOrgId(), false, clock);
        SecurityContextHolder.setContext(
                (SecurityContext) author.getAttribute("SPRING_SECURITY_CONTEXT"));
        try {
            source.documents().forEach(search::upsert);
            var hits = search.query("机械密封", List.of(), 0, 20);
            assertThat(hits.items())
                    .extracting(h -> h.docId())
                    .containsExactlyInAnyOrder(regulation, caseId);
            assertThat(hits.items())
                    .allSatisfy(hit -> assertThat(hit.group()).isEqualTo(SearchGroup.RECORD));
            assertThat(hits.items())
                    .extracting(h -> h.detailRoute())
                    .containsExactlyInAnyOrder(
                            "/demo/requests/" + regulation, "/demo/requests/" + caseId);
            assertThat(hits.total()).isEqualTo(2);
            source.routeTemplate = null;
            var missingRoute = search.query("机械密封", List.of(), 0, 20);
            assertThat(missingRoute.items()).isEmpty();
            assertThat(missingRoute.total()).isZero();
            source.routeTemplate = "https://outside.invalid/docs/{id}";
            assertThat(search.query("机械密封", List.of(), 0, 20).items()).isEmpty();
            source.routeTemplate = "/demo/requests/{id}";
            assertThat(hits.items())
                    .allSatisfy(
                            hit -> assertThat(hit.highlightedSnippet()).doesNotContain("<script>"));
            source.published.remove(caseId);
            assertThat(search.query("机械密封", List.of(), 0, 20).items())
                    .extracting(h -> h.docId())
                    .containsExactly(regulation);
            source.group = null;
            assertThat(search.query("机械密封", List.of(), 0, 20).items()).isEmpty();
            source.group = SearchGroup.RECORD;
            grantUserPermission(users.authorUserId(), "sys:search:admin");
            source.rows.remove(regulation);
            search.rebuildNow();
            assertThat(search.query("机械密封", List.of(), 0, 20).items()).isEmpty();
            assertThat(
                            jdbcTemplate.queryForObject(
                                    "select enabled from sys.srch_doc where doc_type='DEMO_REQ' and doc_id=?",
                                    Boolean.class,
                                    regulation))
                    .isFalse();
        } finally {
            source.rows.clear();
            source.published.clear();
            SecurityContextHolder.clearContext();
        }
    }

    @TestConfiguration
    static class Providers {
        @Bean
        ControlledSource controlledSearchSource(DataScopeChecker scope) {
            return new ControlledSource(scope);
        }
    }

    static class ControlledSource implements SearchSourceProvider {
        final Map<UUID, SearchDocument> rows = new ConcurrentHashMap<>();
        final Set<UUID> published = ConcurrentHashMap.newKeySet();
        final DataScopeChecker scope;
        SearchGroup group = SearchGroup.RECORD;
        String routeTemplate = "/demo/requests/{id}";

        ControlledSource(DataScopeChecker scope) {
            this.scope = scope;
        }

        public String docType() {
            return "DEMO_REQ";
        }

        public SearchGroup group() {
            return group;
        }

        public Collection<SearchDocument> documents() {
            return List.copyOf(rows.values());
        }

        public boolean canRead(UUID actor, UUID id) {
            return published.contains(id) && scope.canRead(docType(), id);
        }

        @Override
        public Optional<String> detailRoute(UUID id) {
            return routeTemplate == null
                    ? Optional.empty()
                    : Optional.of(routeTemplate.replace("{id}", id.toString()));
        }

        void add(UUID id, String title, UUID org, boolean isPublished, Clock clock) {
            rows.put(
                    id,
                    new SearchDocument(
                            docType(),
                            id,
                            title,
                            "机械密封正文 <script>示例</script>",
                            org,
                            null,
                            null,
                            "PUBLIC",
                            OffsetDateTime.now(clock)));
            if (isPublished) published.add(id);
        }
    }
}
