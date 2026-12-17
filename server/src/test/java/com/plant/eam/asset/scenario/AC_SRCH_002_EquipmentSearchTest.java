package com.plant.eam.asset.scenario;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.plant.eam.authz.support.AuthzScenarioSupport;
import com.plant.eam.search.api.SearchGroup;
import com.plant.eam.search.api.SearchPage;
import com.plant.eam.search.app.SearchService;
import com.plant.eam.support.DemoIntegrationTest;
import java.util.*;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.mock.web.MockHttpSession;
import org.springframework.security.core.context.SecurityContext;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.transaction.annotation.Transactional;

@DemoIntegrationTest
@Transactional
@DisplayName("AC-SRCH-002 真实设备来源、当前范围、授权总数及工作台详情路径")
class AC_SRCH_002_EquipmentSearchTest extends AuthzScenarioSupport {
    @Autowired SearchService search;

    @Test
    void pagesOnlyVisibleEquipmentAndOpensTheSameArchive() throws Exception {
        var users = createDemoUsers();
        grantUserPermission(users.authorUserId(), "asset:equipment:view");
        scope(users, "S-A", "D-A");
        scope(users, "S-B", "D-B");
        UUID visible = classification("S-A", "D-A");
        UUID crossed = classification("S-B", "D-A");
        // 先填满一个内部候选批次，避免实现只查前 N 条再做权限过滤。
        authzJdbc.update(
                """
                insert into asset.equipment(equip_code,name,class_id,specialty_code,domain_code,owner_org_id,use_status)
                select 'EQ'||(8300000+n)::text,'清水循环泵',id,specialty_code,domain_code,?,'RUNNING'
                from asset.equip_class cross join generate_series(100,299) n where id=?
                """,
                organizationId(users.approverUserId()),
                visible);
        var ids = new ArrayList<UUID>();
        for (int i = 0; i < 23; i++) ids.add(equipment(visible, users.authorOrgId(), i));
        UUID outside = equipment(visible, organizationId(users.approverUserId()), 23);
        equipment(crossed, users.authorOrgId(), 24);
        authzJdbc.update(
                "insert into sys.auth_doc_participant(doc_type,doc_id,user_id,part_role) values('EQUIPMENT',?,?,'AUTHOR')",
                outside,
                users.authorUserId());
        var session = rebuild(users);
        var all = new ArrayList<UUID>();
        for (int i = 0; i < 3; i++) {
            var page = query(session, "清水循环泵", i);
            assertThat(page.total()).isEqualTo(23);
            assertThat(page.items()).hasSize(i == 2 ? 3 : 10);
            for (var hit : page.items()) {
                assertThat(hit.group()).isEqualTo(SearchGroup.EQUIPMENT);
                assertThat(hit.detailRoute()).isEqualTo("/asset/equipments/" + hit.docId());
                all.add(hit.docId());
            }
        }
        assertThat(all)
                .containsExactlyElementsOf(
                        ids.stream().sorted(Comparator.comparing(UUID::toString)).toList());
        assertThat(query(session, "清水循环泵", 3).items()).isEmpty();
        assertThat(query(session, "清水循环泵", 0).items())
                .extracting(SearchPage.Hit::docId)
                .containsExactlyElementsOf(all.subList(0, 10));
        mockMvc.perform(get("/api/v1/asset/equipments/{id}", all.getFirst()).session(session))
                .andExpect(status().isOk());
        mockMvc.perform(get("/api/v1/asset/equipments/{id}", outside).session(session))
                .andExpect(status().isNotFound());
    }

    @Test
    void matchesCodeNameAndCurrentTagButNotPrivateOrHistoricalFields() throws Exception {
        var users = createDemoUsers();
        grantUserPermission(users.authorUserId(), "asset:equipment:view");
        scope(users, "S-A", "D-A");
        UUID c = classification("S-A", "D-A");
        UUID installed = equipment(c, users.authorOrgId(), 1);
        UUID removed = equipment(c, users.authorOrgId(), 2);
        UUID location =
                authzJdbc.queryForObject(
                        "insert into asset.location(code,name,node_type,path,depth) values('SRCH-A','检索位置','SITE','/srch/',1) returning id",
                        UUID.class);
        authzJdbc.update(
                "update asset.equipment set location_id=?,tag_no='P-615-A' where id=?",
                location,
                installed);
        authzJdbc.update(
                "update asset.equipment set tag_no='HISTORY997',use_status='SCRAPPED' where id=?",
                removed);
        var session = rebuild(users);
        for (var q : List.of("EQ8300001", "eq83000", "循环泵", "P-615-A", "615-a")) {
            var page = query(session, q, 0);
            assertThat(page.items()).extracting(SearchPage.Hit::docId).contains(installed);
            assertThat(page.items())
                    .filteredOn(h -> installed.equals(h.docId()))
                    .singleElement()
                    .satisfies(
                            hit -> {
                                assertThat(hit.title()).isEqualTo("P-615-A 清水循环泵");
                                assertThat(hit.snippet()).isEqualTo("EQ8300001 P-615-A 清水循环泵");
                            });
        }
        for (var q : List.of("HISTORY997", "PRIVATE8899", "EQ830%1", "E_8300001"))
            assertThat(query(session, q, 0).total()).isZero();
    }

    @Test
    void highlightsLiteralEquipmentIdentifiersAndEscapesTheOriginalText() throws Exception {
        var users = createDemoUsers();
        grantUserPermission(users.authorUserId(), "asset:equipment:view");
        scope(users, "S-A", "D-A");
        var c = classification("S-A", "D-A");
        var equipment = equipment(c, users.authorOrgId(), 1);
        var location =
                authzJdbc.queryForObject(
                        "insert into asset.location(code,name,node_type,path,depth) values('SRCH-L','检索位置','SITE','/srch-l/',1) returning id",
                        UUID.class);
        authzJdbc.update(
                "update asset.equipment set name=?,location_id=?,tag_no=? where id=?",
                "P-615-A 备用 R&D <A组>",
                location,
                "P-615-A",
                equipment);
        var session = rebuild(users);
        var tagHit = query(session, "p-615-a", 0);
        assertThat(tagHit.total()).isEqualTo(1);
        assertThat(tagHit.items())
                .singleElement()
                .satisfies(
                        hit -> {
                            assertThat(hit.docId()).isEqualTo(equipment);
                            assertThat(hit.snippet())
                                    .isEqualTo("EQ8300001 P-615-A P-615-A 备用 R&D <A组>");
                            assertThat(hit.highlightedSnippet())
                                    .isEqualTo(
                                            "EQ8300001 <mark>P-615-A</mark> <mark>P-615-A</mark> 备用 R&amp;D &lt;A组&gt;");
                        });
        assertThat(query(session, "R&D <A组>", 0).items())
                .singleElement()
                .satisfies(
                        hit ->
                                assertThat(hit.highlightedSnippet())
                                        .isEqualTo(
                                                "EQ8300001 P-615-A P-615-A 备用 <mark>R&amp;D &lt;A组&gt;</mark>"));
        // 不连续的词仍沿用原来的全文分词命中和高亮，不能把零散词伪装成连续命中。
        assertThat(query(session, "备用 P-615-A", 0).items())
                .singleElement()
                .satisfies(
                        hit ->
                                assertThat(hit.highlightedSnippet())
                                        .contains("<mark>")
                                        .doesNotContain("<mark>备用 P-615-A</mark>"));
    }

    @Test
    void rechecksScopeAndContentInsteadOfTrustingAnOldOrPublicIndex() throws Exception {
        var users = createDemoUsers();
        grantUserPermission(users.authorUserId(), "asset:equipment:view");
        scope(users, "S-A", "D-A");
        UUID c = classification("S-A", "D-A");
        UUID changed = equipment(c, users.authorOrgId(), 1);
        UUID moved = equipment(c, users.authorOrgId(), 2);
        UUID unchanged = equipment(c, users.authorOrgId(), 3);
        var session = rebuild(users);
        assertThat(query(session, "清水循环泵", 0).total()).isEqualTo(3);
        authzJdbc.update("update asset.equipment set name='新名称' where id=?", changed);
        authzJdbc.update(
                "update asset.equipment set owner_org_id=? where id=?",
                organizationId(users.approverUserId()),
                moved);
        assertThat(query(session, "清水循环泵", 0).items())
                .extracting(SearchPage.Hit::docId)
                .containsExactly(unchanged);
        authzJdbc.update("update sys.srch_doc set visibility='PUBLIC' where doc_id=?", unchanged);
        assertThat(query(session, "清水循环泵", 0).total()).isZero();
        authzJdbc.update("update sys.srch_doc set visibility='SCOPED' where doc_id=?", unchanged);
        authzJdbc.update(
                "delete from sys.auth_role_permission where role_id=? and permission_code='asset:equipment:view'",
                authorRoleId(users));
        assertThat(query(session, "清水循环泵", 0).total()).isZero();
    }

    private MockHttpSession rebuild(DemoUsers users) throws Exception {
        grantUserPermission(users.authorUserId(), "sys:search:admin");
        var session = login(users.authorUsername(), users.authorPassword());
        SecurityContextHolder.setContext(
                (SecurityContext) session.getAttribute("SPRING_SECURITY_CONTEXT"));
        try {
            search.rebuildNow();
        } finally {
            SecurityContextHolder.clearContext();
        }
        return session;
    }

    private SearchPage query(MockHttpSession session, String q, int page) throws Exception {
        var result =
                mockMvc.perform(
                                get("/api/v1/search")
                                        .param("q", q)
                                        .param("types", "EQUIPMENT")
                                        .param("page", String.valueOf(page))
                                        .param("size", "10")
                                        .session(session))
                        .andExpect(status().isOk())
                        .andReturn();
        return objectMapper.readValue(
                result.getResponse().getContentAsByteArray(), SearchPage.class);
    }

    private void scope(DemoUsers users, String specialty, String domain) {
        authzJdbc.update(
                """
                insert into sys.auth_scope_rule(id,role_id,access,doc_types,org_scope,specialty_scope,specialty_codes,domain_scope,domain_codes,version)
                values(?,?,'READ',ARRAY['EQUIPMENT']::varchar(40)[],'SELF_ORG','SPECIFIED',ARRAY[?]::varchar(32)[],'SPECIFIED',ARRAY[?]::varchar(32)[],0)
                """,
                UUID.randomUUID(),
                authorRoleId(users),
                specialty,
                domain);
    }

    private UUID classification(String specialty, String domain) {
        UUID id = UUID.randomUUID();
        authzJdbc.update(
                "insert into asset.equip_class(id,path,level,code,name,domain_code,specialty_code) values(?,?,1,?,'检索范围测试',?,?)",
                id,
                "/" + id + "/",
                id.toString(),
                domain,
                specialty);
        return id;
    }

    private UUID equipment(UUID classification, UUID org, int index) {
        return authzJdbc.queryForObject(
                """
                insert into asset.equipment(equip_code,name,class_id,specialty_code,domain_code,owner_org_id,use_status,remark)
                select ?,'清水循环泵',id,specialty_code,domain_code,?,'RUNNING','PRIVATE8899' from asset.equip_class where id=? returning id
                """,
                UUID.class,
                "EQ" + (8300000 + index),
                org,
                classification);
    }
}
