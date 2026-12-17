package com.plant.eam.asset.scenario;

import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

import com.plant.eam.authz.support.AuthzScenarioSupport;
import com.plant.eam.support.DemoIntegrationTest;
import java.util.UUID;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockHttpSession;
import org.springframework.transaction.annotation.Transactional;

@DemoIntegrationTest
@Transactional
@DisplayName("AC-ASSET-003 W02/W03 同位换装、实物直选与可见安装分页")
class AC_ASSET_003_EquipmentLedgerReadHttpTest extends AuthzScenarioSupport {
    private static final String LEDGER = "/api/v1/asset/equipments/ledger";
    private static final String HISTORY = "/api/v1/asset/equipments/{id}/installations";
    private UUID unit, tag, hiddenTag, pumps, hiddenClass, oldPump, newPump, hiddenPump;
    private UUID oldInstall, newInstall, foreignOrg;

    @Test
    void currentAndHistoricalWindowsKeepTheOriginalPhysicalIdentity() throws Exception {
        var session = fixture(true);
        mockMvc.perform(get(LEDGER).session(session).param("q", "p-101"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.total").value(1))
                .andExpect(jsonPath("$.items[0].id").value(newPump.toString()))
                .andExpect(jsonPath("$.items[0].useStatus").value("RUNNING"));
        mockMvc.perform(get(LEDGER).session(session).param("q", "eq0000001"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.items[0].id").value(oldPump.toString()))
                .andExpect(jsonPath("$.items[0].tagNo").doesNotExist())
                .andExpect(jsonPath("$.items[0].locationId").doesNotExist());
        for (int page = 1; page <= 3; page++) {
            var result =
                    mockMvc.perform(
                                    get(LEDGER)
                                            .session(session)
                                            .param("history", "true")
                                            .param("q", " P-101 ")
                                            .param("locationId", unit.toString())
                                            .param("classId", pumps.toString())
                                            .param("page", Integer.toString(page))
                                            .param("size", "1"))
                            .andExpect(status().isOk())
                            .andExpect(jsonPath("$.total").value(2));
            if (page == 1)
                result.andExpect(jsonPath("$.items[0].id").value(oldPump.toString()))
                        .andExpect(
                                jsonPath("$.items[0].installationId").value(oldInstall.toString()))
                        .andExpect(jsonPath("$.items[0].locationId").value(tag.toString()))
                        .andExpect(jsonPath("$.items[0].removedAt").exists())
                        .andExpect(jsonPath("$.items[0].useStatus").doesNotExist())
                        .andExpect(jsonPath("$.items[0].techStatus").doesNotExist());
            else if (page == 2)
                result.andExpect(jsonPath("$.items[0].id").value(newPump.toString()))
                        .andExpect(
                                jsonPath("$.items[0].installationId").value(newInstall.toString()))
                        .andExpect(jsonPath("$.items[0].removedAt").doesNotExist())
                        .andExpect(jsonPath("$.items[0].useStatus").value("RUNNING"));
            else result.andExpect(jsonPath("$.items").isEmpty());
        }
        for (var q : new String[] {"P-%", "P-10_", "PRIVATE", "HIDDEN-01", "EQ0000003"})
            mockMvc.perform(get(LEDGER).session(session).param("history", "true").param("q", q))
                    .andExpect(status().isOk())
                    .andExpect(jsonPath("$.total").value(0));
    }

    @Test
    void bothHistoricalProjectionsHideRevokedLocationsEvenInTotals() throws Exception {
        var session = fixture(true);
        mockMvc.perform(get(HISTORY, oldPump).session(session))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.total").value(1))
                .andExpect(jsonPath("$.items[0].id").value(oldInstall.toString()))
                .andExpect(jsonPath("$.items[0].equipmentId").value(oldPump.toString()))
                .andExpect(jsonPath("$.items[0].tagNo").value("P-101"))
                .andExpect(jsonPath("$.items[0].installSource").doesNotExist());
        mockMvc.perform(
                        get(HISTORY, oldPump)
                                .session(session)
                                .param("installationId", newInstall.toString()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.total").value(0));
        mockMvc.perform(
                        get(HISTORY, oldPump)
                                .session(session)
                                .param("installationId", oldInstall.toString()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.items[0].id").value(oldInstall.toString()));
        mockMvc.perform(get(HISTORY, hiddenPump).session(session)).andExpect(status().isNotFound());
        mockMvc.perform(get(LEDGER).session(session).param("locationId", hiddenTag.toString()))
                .andExpect(status().isNotFound());
        mockMvc.perform(get(LEDGER).session(session).param("classId", hiddenClass.toString()))
                .andExpect(status().isNotFound());

        // 收窄原位置的组织范围，故意保留设备自身 READ，证明两处都在分页之前求交集。
        authzJdbc.update(
                "update asset.location set effective_owner_org_id=? where id=?", foreignOrg, tag);
        mockMvc.perform(get(LEDGER).session(session).param("history", "true"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.total").value(0))
                .andExpect(jsonPath("$.items").isEmpty());
        mockMvc.perform(get(HISTORY, oldPump).session(session))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.total").value(0));
    }

    @Test
    void equipmentPermissionAloneDoesNotGrantLocationOrClassQueries() throws Exception {
        var session = fixture(false);
        mockMvc.perform(get(LEDGER).session(session).param("q", "循环泵"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.total").value(2));
        mockMvc.perform(get(LEDGER).session(session).param("history", "true"))
                .andExpect(status().isForbidden());
        mockMvc.perform(get(LEDGER).session(session).param("locationId", tag.toString()))
                .andExpect(status().isForbidden());
        mockMvc.perform(get(LEDGER).session(session).param("classId", pumps.toString()))
                .andExpect(status().isForbidden());
        mockMvc.perform(get(HISTORY, oldPump).session(session)).andExpect(status().isForbidden());
        mockMvc.perform(get(LEDGER).session(session).param("size", "501"))
                .andExpect(status().isBadRequest());
        mockMvc.perform(get(LEDGER).session(session).param("q", "x".repeat(201)))
                .andExpect(status().isBadRequest());
    }

    private MockHttpSession fixture(boolean includeTrees) throws Exception {
        var users = createDemoUsers();
        var role = authorRoleId(users);
        var own = users.authorOrgId();
        foreignOrg = organizationId(users.approverUserId());
        grantUserPermission(users.authorUserId(), "asset:equipment:view");
        for (var value : new String[] {"A", "B"})
            authzJdbc.update(
                    """
                    insert into sys.auth_scope_rule(role_id,access,doc_types,org_scope,specialty_scope,specialty_codes,domain_scope,domain_codes)
                    values(?,'READ',ARRAY['EQUIPMENT']::varchar(40)[],'SELF_ORG','SPECIFIED',ARRAY[?]::varchar(32)[],'SPECIFIED',ARRAY[?]::varchar(32)[])
                    """,
                    role,
                    "S-" + value,
                    "D-" + value);
        if (includeTrees) {
            grantUserPermission(users.authorUserId(), "asset:location:view");
            grantUserPermission(users.authorUserId(), "asset:class:view");
            authzJdbc.update(
                    """
                    insert into sys.auth_scope_rule(role_id,access,doc_types,org_scope,specialty_scope,specialty_codes)
                    values(?,'READ',ARRAY['ASSET_LOCATION']::varchar(40)[],'SELF_ORG','ALL',null),
                          (?,'READ',ARRAY['ASSET_CLASS']::varchar(40)[],'ALL','SPECIFIED',ARRAY['S-A']::varchar(32)[])
                    """,
                    role,
                    role);
        }
        pumps = classification(null, "S-A");
        var leaf = classification(pumps, "S-A");
        hiddenClass = classification(null, "S-B");
        unit = location(null, own, "UNIT", null);
        tag = location(unit, own, "TAG", "P-101");
        hiddenTag = location(unit, foreignOrg, "TAG", "HIDDEN-01");
        oldPump = pump(leaf, own, null, "EQ0000001");
        newPump = pump(leaf, own, tag, "EQ0000002");
        // S-B 与 D-A 分别出现在两条授权，不能拼成一条；参与者也不扩展设备台账权限。
        hiddenPump = pump(hiddenClass, own, null, "EQ0000003");
        authzJdbc.update(
                "insert into sys.auth_doc_participant(doc_type,doc_id,user_id,part_role)"
                        + " values('EQUIPMENT',?,?,'AUTHOR')",
                hiddenPump,
                users.authorUserId());
        install(oldPump, hiddenTag, "2026-01-01", "2026-02-01");
        install(hiddenPump, tag, "2026-02-01", "2026-03-01");
        oldInstall = install(oldPump, tag, "2026-03-01", "2026-10-01");
        newInstall = install(newPump, tag, "2026-10-01", null);
        return login(users.authorUsername(), users.authorPassword());
    }

    private UUID classification(UUID parent, String specialty) {
        UUID id = UUID.randomUUID();
        authzJdbc.update(
                """
                insert into asset.equip_class(id,parent_id,path,level,code,name,domain_code,specialty_code)
                values(?,?,?,?,?,'泵','D-A',?)
                """,
                id,
                parent,
                (parent == null ? "/" : "/" + parent + "/") + id + "/",
                parent == null ? 1 : 2,
                id.toString(),
                specialty);
        return id;
    }

    private UUID location(UUID parent, UUID owner, String type, String tagNo) {
        UUID id = UUID.randomUUID();
        authzJdbc.update(
                """
                insert into asset.location(id,parent_id,path,depth,node_type,code,tag_no,name,effective_owner_org_id)
                values(?,?,?,?,?,?,?,'位置',?)
                """,
                id,
                parent,
                (parent == null ? "/" : "/" + parent + "/") + id + "/",
                parent == null ? 1 : 2,
                type,
                id.toString().substring(0, 16),
                tagNo,
                owner);
        return id;
    }

    private UUID pump(UUID classification, UUID owner, UUID position, String code) {
        return authzJdbc.queryForObject(
                """
                insert into asset.equipment(equip_code,name,class_id,specialty_code,domain_code,owner_org_id,location_id,tag_no,use_status)
                select ?,'循环泵',id,specialty_code,domain_code,?,?,'P-101',? from asset.equip_class where id=? returning id
                """,
                UUID.class,
                code,
                owner,
                position,
                position == null ? "SCRAPPED" : "RUNNING",
                classification);
    }

    private UUID install(UUID equipment, UUID position, String start, String end) {
        return authzJdbc.queryForObject(
                """
                insert into asset.install_hist(equipment_id,location_id,installed_at,removed_at,install_source)
                values(?,?,?::timestamptz,?::timestamptz,'{"note":"PRIVATE"}'::jsonb) returning id
                """,
                UUID.class,
                equipment,
                position,
                start,
                end);
    }
}
