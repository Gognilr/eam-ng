package com.plant.eam.asset.support;

import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;

import com.plant.eam.authz.support.AuthzScenarioSupport;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.springframework.mock.web.MockHttpSession;
import org.springframework.test.web.servlet.ResultActions;

public abstract class EquipmentParameterSupport extends AuthzScenarioSupport {
    protected static final String URL = "/api/v1/asset/equipments/{id}/parameters";
    protected final UUID asset = UUID.randomUUID(),
            classification = UUID.randomUUID(),
            template = UUID.randomUUID(),
            original = UUID.randomUUID();
    protected DemoUsers user;
    protected UUID role;
    protected MockHttpSession session;

    @BeforeEach
    void initEquipment() throws Exception {
        user = createDemoUsers();
        role = authorRoleId(user);
        grantUserPermission(user.authorUserId(), "asset:equipment:view");
        for (String suffix : new String[] {"A", "B"})
            authzJdbc.update(
                    """
                    insert into sys.auth_scope_rule(role_id,access,doc_types,org_scope,specialty_scope,specialty_codes,domain_scope,domain_codes)
                    values(?,'READ',ARRAY['EQUIPMENT']::varchar(40)[],'SELF_ORG','SPECIFIED',ARRAY[?]::varchar(32)[],'SPECIFIED',ARRAY[?]::varchar(32)[])
                    """,
                    role,
                    "S-" + suffix,
                    "D-" + suffix);
        authzJdbc.update(
                "insert into asset.equip_class(id,path,level,code,name,domain_code,specialty_code) values(?,?,1,?,'测试分类','D-A','S-A')",
                classification,
                "/" + classification + "/",
                classification.toString());
        pump(asset, "EQ0000001", "原实物", "D-A");
        authzJdbc.update(
                "insert into sys.attr_template(id,code,name,target_kind,target_ref,enabled) values(?,?,'内部模板名称','EQUIP_CLASS',?,false)",
                template,
                "Q682_" + template,
                classification.toString());
        session = login(user.authorUsername(), user.authorPassword());
    }

    protected void pump(UUID id, String code, String name, String domain) {
        authzJdbc.update(
                "insert into asset.equipment(id,equip_code,name,class_id,specialty_code,domain_code,owner_org_id,use_status,version) values(?,?,?,?,'S-A',?,?,'SCRAPPED',7)",
                id,
                code,
                name,
                classification,
                domain,
                user.authorOrgId());
    }

    protected void bind(String definition, String values) {
        authzJdbc.update(
                "insert into sys.attr_template_version(id,template_id,version_no,status,definition) values(?,?,1,'RETIRED',cast(? as jsonb))",
                original,
                template,
                definition);
        authzJdbc.update(
                "update asset.equipment set attrs=cast(? as jsonb),attr_version_id=? where id=?",
                values,
                original,
                asset);
    }

    protected ResultActions parameters() throws Exception {
        return mockMvc.perform(get(URL, asset).session(session));
    }
}
