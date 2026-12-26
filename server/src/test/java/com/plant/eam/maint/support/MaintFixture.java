package com.plant.eam.maint.support;

import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

import com.plant.eam.authz.support.AuthzScenarioSupport;
import com.plant.eam.support.DemoScenarioSupport.DemoUsers;
import java.util.*;
import java.util.concurrent.atomic.AtomicInteger;
import org.springframework.mock.web.MockHttpSession;
import org.springframework.test.web.servlet.ResultActions;
import tools.jackson.databind.JsonNode;

public abstract class MaintFixture extends AuthzScenarioSupport {
    protected static final String BASE = "/api/v1/maint/work-orders";
    protected DemoUsers users;
    protected MockHttpSession session;
    protected UUID old, tag, hist, role, unit;
    protected static final AtomicInteger codes = new AtomicInteger(6500000);

    protected void setupActor() throws Exception {
        setupActor(true);
    }

    protected void setupActor(boolean mockLogin) throws Exception {
        users = createDemoUsers();
        role = authorRoleId(users);
        unit = users.authorOrgId();
        for (String perm :
                List.of(
                        "view",
                        "create",
                        "take",
                        "evaluate",
                        "territory",
                        "return",
                        "dispatch",
                        "execute")) {
            String code = "maint:wo:" + perm;

            grantUserPermission(users.authorUserId(), code);
        }
        grantUserPermission(users.authorUserId(), "asset:equipment:view");
        grantUserPermission(users.authorUserId(), "asset:location:view");
        for (String type : List.of("WO", "EQUIPMENT", "ASSET_LOCATION")) {
            authzJdbc.update(
                    "insert into sys.auth_scope_rule(id,role_id,access,doc_types,org_scope,version) values(uuidv7(),?,'WRITE',ARRAY[?]::varchar(40)[],'ALL',0)",
                    role,
                    type);
        }
        if (mockLogin) session = login(users.authorUsername(), users.authorPassword());
        old = UUID.randomUUID();
        tag = UUID.randomUUID();
        hist = UUID.randomUUID();
        UUID kind = UUID.randomUUID();
        authzJdbc.update(
                "insert into asset.equip_class(id,path,level,code,name,specialty_code,domain_code) values(?,?,1,?,'泵','S-A','D-A')",
                kind,
                "/" + kind + "/",
                kind.toString());
        authzJdbc.update(
                "insert into asset.location(id,path,depth,node_type,code,tag_no,name,effective_owner_org_id) values(?,?,1,'TAG',?,?,'泵位',?)",
                tag,
                "/" + tag + "/",
                tag.toString().substring(0, 16),
                "P-" + codes.incrementAndGet(),
                unit);
        authzJdbc.update(
                "insert into asset.equipment(id,equip_code,name,class_id,specialty_code,domain_code,use_status,owner_org_id) values(?,?,'原泵',?,'S-A','D-A','STANDBY',?)",
                old,
                "EQ" + codes.incrementAndGet(),
                kind,
                unit);
        authzJdbc.update(
                "insert into asset.install_hist(id,equipment_id,location_id,installed_at,removed_at) values(?,?,?,'2020-01-01T00:00+08','2020-01-02T00:00+08')",
                hist,
                old,
                tag);
    }

    protected Map<String, Object> report() {
        return new HashMap<>(
                Map.of(
                        "equipmentId",
                        old,
                        "locationId",
                        tag,
                        "installationId",
                        hist,
                        "occurredAt",
                        "2020-01-01T23:59:00+08:00",
                        "symptom",
                        "异响"));
    }

    protected ResultActions send(String path, Object body) throws Exception {
        return mockMvc.perform(
                post(BASE + path)
                        .session(session)
                        .with(csrf())
                        .contentType("application/json")
                        .content(objectMapper.writeValueAsString(body)));
    }

    protected JsonNode read(ResultActions r) throws Exception {
        return objectMapper.readTree(r.andReturn().getResponse().getContentAsByteArray());
    }

    protected JsonNode getOrder(UUID id) throws Exception {
        return read(
                mockMvc.perform(get(BASE + "/" + id).session(session)).andExpect(status().isOk()));
    }

    protected ResultActions act(UUID id, String action, int version, Map<String, Object> fields)
            throws Exception {
        var body = new HashMap<>(fields);
        body.put("version", version);
        return send("/" + id + "/actions/" + action, body);
    }

    protected JsonNode ok(UUID id, String action, int version, Map<String, Object> fields)
            throws Exception {
        return read(act(id, action, version, fields).andExpect(status().isOk()));
    }

    protected UUID publish(String code, Map<String, Object> outputs) {
        UUID set =
                authzJdbc.queryForObject(
                        "insert into sys.rule_set(type_code,name) values(?,?) on conflict(type_code) do update set name=excluded.name returning id",
                        UUID.class,
                        code,
                        code);
        UUID version =
                authzJdbc.queryForObject(
                        "insert into sys.rule_set_version(rule_set_id,version_no,status,hit_policy,effective_from,published_at) select ?,coalesce(max(version_no),0)+1,'PUBLISHED',?,clock_timestamp()-interval '1 day',clock_timestamp() from sys.rule_set_version where rule_set_id=? returning id",
                        UUID.class,
                        set,
                        Set.of("MAINT_STAGE", "MAINT_ACCEPT").contains(code) ? "MERGE" : "FIRST",
                        set);
        authzJdbc.update(
                "insert into sys.rule_row(version_id,seq,name,condition,outputs) values(?,1,'虚构检验','{\"always\":true}',?::jsonb)",
                version,
                objectMapper.writeValueAsString(outputs));
        return version;
    }

    protected void configure() {
        authzJdbc.update(
                "update sys.org_person set specialty_codes=ARRAY['S-A'] where id=?",
                personId(users.authorUserId()));
        authzJdbc.update(
                "insert into maint.wo_type(code,default_priority,number_rule_code,enabled) values('FAULT','NORMAL','WO',true) on conflict do nothing");
        authzJdbc.update(
                "insert into maint.exec_unit(org_id,specialty_code,enabled) values(?,'S-A',true) on conflict do nothing",
                unit);
        authzJdbc.update(
                "insert into sys.cfg_number_rule(code,name,segments,enabled) values('WO','维修工单',cast(? as jsonb),true) on conflict(code) do nothing",
                "[{\"type\":\"TEXT\",\"value\":\"WO-GZ-\"},{\"type\":\"DATE\",\"format\":\"yyyy\"},{\"type\":\"TEXT\",\"value\":\"-\"},{\"type\":\"SEQ\",\"width\":5,\"reset\":\"YEAR\"}]");
        publish(
                "MAINT_STAGE",
                Map.of(
                        "TERRITORY_CONFIRM",
                        false,
                        "EVALUATION",
                        false,
                        "APPROVAL",
                        false,
                        "ACCEPTANCE",
                        true));
        publish("MAINT_PROJECT_BOUNDARY", Map.of("action", "NONE"));
        publish("MAINT_FLOW", Map.of("flowCode", "WO_STANDARD"));
        publish(
                "MAINT_SLA",
                Map.of("responseMin", 60, "completeHours", 24, "pauseStopsClock", false));
        publish(
                "MAINT_ACCEPT",
                Map.of("levels", List.of(Map.of("name", "属地验收", "signatureRequired", true))));
        publish("MAINT_REWORK", Map.of("reworkDays", 30, "samePartRequired", true));
        publish("MAINT_DISPATCH", Map.of("execUnitKind", "ORG", "execOrgId", unit));
    }

    protected UUID draft() throws Exception {
        var created = read(send("", report()).andExpect(status().isCreated()));
        return UUID.fromString(created.path("id").asText());
    }

    protected void facts(UUID id, int version) throws Exception {
        ok(id, "confirm-repair", version, Map.of("estCostTotal", 0, "repairMode", "SELF"));
        ok(id, "confirm-shutdown", version + 1, Map.of("needShutdown", false));
    }

    protected UUID pending() throws Exception {
        var id = draft();
        facts(id, 0);
        ok(id, "submit", 2, Map.of());
        ok(id, "dispatch", 3, Map.of("execOrgId", unit));
        return id;
    }

    protected org.springframework.mock.web.MockHttpSession local() throws Exception {
        var member = createDemoUsers();
        authzJdbc.update(
                "update sys.org_post set org_unit_id=? where id in(select post_id from sys.org_person_post where person_id=?)",
                unit,
                personId(member.authorUserId()));
        for (String code :
                List.of(
                        "asset:equipment:view",
                        "asset:location:view",
                        "maint:wo:view",
                        "maint:wo:territory")) grantUserPermission(member.authorUserId(), code);
        for (String kind : List.of("WO", "ASSET_LOCATION", "EQUIPMENT"))
            authzJdbc.update(
                    "insert into sys.auth_scope_rule(id,role_id,access,doc_types,org_scope,version) values(uuidv7(),?,'WRITE',ARRAY[?]::varchar(40)[],'ALL',0)",
                    authorRoleId(member),
                    kind);
        return login(member.authorUsername(), member.authorPassword());
    }

    protected void detachedPhoto(UUID id, UUID photo) {
        String volume = "Q647" + UUID.randomUUID().toString().substring(0, 8);
        UUID blob = UUID.randomUUID();
        authzJdbc.update(
                "insert into sys.file_volume(code,name,root_path,kind) values(?,'元数据','E:/unused-wo-metadata','LOCAL')",
                volume);
        authzJdbc.update(
                "insert into sys.file_blob(id,sha256,size_bytes,mime_type,volume_code,rel_path) values(?,?,1,'image/png',?,'no-content.png')",
                blob,
                (UUID.randomUUID().toString() + UUID.randomUUID()).replace("-", ""),
                volume);
        authzJdbc.update(
                "insert into sys.file_object(id,blob_id,category,original_name,uploader_id,status) values(?,?,'PHOTO','完工.png',?,'ACTIVE')",
                photo,
                blob,
                users.authorUserId());
        authzJdbc.update(
                "insert into sys.file_ref(file_id,doc_type,doc_id,category,removed) values(?,'WO',?,'PHOTO',true)",
                photo,
                id);
    }

    protected UUID executionRound(UUID order, int version) {
        return authzJdbc.queryForObject(
                "select id from maint.wo_execution where wo_id=? and version<=? and action in ('start','accept-fail') order by version desc limit 1",
                UUID.class,
                order,
                version);
    }
}
