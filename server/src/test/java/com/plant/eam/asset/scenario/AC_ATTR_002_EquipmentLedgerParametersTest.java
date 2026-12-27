package com.plant.eam.asset.scenario;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

import com.plant.eam.asset.support.EquipmentParameterSupport;
import com.plant.eam.support.DemoIntegrationTest;
import java.nio.charset.StandardCharsets;
import java.util.*;
import org.junit.jupiter.api.*;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.test.web.servlet.ResultActions;
import org.springframework.transaction.annotation.Transactional;

@DemoIntegrationTest
@Transactional
@DisplayName("AC-ATTR-002 W02 仅在可见子类内按原版相容参数筛选、分侧和分页")
class AC_ATTR_002_EquipmentLedgerParametersTest extends EquipmentParameterSupport {
    private static final String SEARCH = "/api/v1/asset/equipments/ledger/search";
    private static final String POWER =
            """
        {"code":"power","name":"额定功率","type":"NUMBER","unit":"kW","searchable":true,"listable":true}""";
    private static final String OUTLET =
            """
        {"code":"outlet","name":"出口压力","type":"NUMBER","unit":"MPa","searchable":true,"listable":true}""";
    private final UUID current = UUID.randomUUID(), second = UUID.randomUUID();
    private UUID root;

    @BeforeEach
    void preparePumpClass() throws Exception {
        grantUserPermission(user.authorUserId(), "asset:class:view");
        authzJdbc.update(
                """
            insert into sys.auth_scope_rule(role_id,access,doc_types,org_scope,specialty_scope,specialty_codes)
            values(?,'READ',ARRAY['ASSET_CLASS']::varchar(40)[],'ALL','SPECIFIED',ARRAY['S-A']::varchar(32)[])
            """,
                role);
        root = parent(null, 1);
        UUID group = parent(root, 2);
        authzJdbc.update(
                "update asset.equip_class set parent_id=?,level=3,path=? where id=?",
                group,
                "/" + root + "/" + group + "/" + classification + "/",
                classification);
        authzJdbc.update("update sys.attr_template set enabled=true where id=?", template);
        for (var unit : List.of("kW", "MPa", "W"))
            authzJdbc.update(
                    """
                insert into sys.cfg_dict_item(type_code,code,name,sort,builtin,enabled)
                values('UNIT',?,?,0,false,true) on conflict(type_code,code) do update set enabled=true
                """,
                    unit,
                    unit);
        session = login(user.authorUsername(), user.authorPassword());
    }

    private UUID parent(UUID parent, int level) {
        UUID id = UUID.randomUUID();
        authzJdbc.update(
                """
            insert into asset.equip_class(id,parent_id,path,level,code,name,domain_code,specialty_code)
            values(?,?,?,?,?,'泵分类','D-A','S-A')
            """,
                id,
                parent,
                (parent == null ? "/" : "/" + parent + "/") + id + "/",
                level,
                id.toString());
        return id;
    }

    private void publish(UUID version, int number, String fields) throws Exception {
        authzJdbc.update(
                """
            insert into sys.attr_template_version(id,template_id,version_no,definition)
            values(?,?,?,?::jsonb)
            """,
                version,
                template,
                number,
                "{\"fields\":[" + fields + "]}");
        mockMvc.perform(
                        post("/api/v1/attr/versions/{id}/actions/publish", version)
                                .with(
                                        user("publisher")
                                                .authorities(
                                                        new SimpleGrantedAuthority(
                                                                "sys:attr:publish")))
                                .with(csrf())
                                .contentType("application/json")
                                .content("{\"version\":0}"))
                .andExpect(status().isOk());
    }

    private void values(UUID equipment, UUID version, String json) {
        assertThat(
                        authzJdbc.update(
                                "update asset.equipment set attr_version_id=?,attrs=?::jsonb where id=?",
                                version,
                                json,
                                equipment))
                .isOne();
    }

    private void twoVersions() throws Exception {
        publish(original, 1, POWER);
        values(asset, original, "{\"power\":10.00}");
        publish(current, 2, POWER + "," + OUTLET);
        pump(second, "EQ0000002", "新版泵", "D-A");
        values(second, current, "{\"power\":10,\"outlet\":0}");
    }

    private ResultActions query(String fields) throws Exception {
        return mockMvc.perform(
                post(SEARCH)
                        .session(session)
                        .with(csrf())
                        .contentType("application/json")
                        .content(
                                "{\"classId\":\""
                                        + classification
                                        + "\",\"versionId\":\""
                                        + current
                                        + "\","
                                        + fields
                                        + "}"));
    }

    @Test
    void addingPressureDoesNotHideOldPowerOrTurnMissingPressureIntoZero() throws Exception {
        twoVersions();
        query(
                        """
          "columns":["power","outlet"],"condition":{"all":[{"fact":"equipment.attr.power","op":"eq","value":10}]}
          """)
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.total").value(2))
                .andExpect(jsonPath("$.items[0].equipment.id").value(asset.toString()))
                .andExpect(jsonPath("$.items[0].values.power").value("10.00"))
                .andExpect(jsonPath("$.items[0].values.outlet").doesNotExist())
                .andExpect(jsonPath("$.items[1].values.outlet").value("0"));
        query(
                        """
          "condition":{"all":[{"fact":"equipment.attr.outlet","op":"eq","value":0}]}
          """)
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.total").value(1))
                .andExpect(jsonPath("$.items[0].equipment.id").value(second.toString()))
                .andExpect(jsonPath("$.items[0].values").isEmpty());
        parameters()
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.parameters[0].values[0]").value("10.00"));
    }

    @Test
    void oldMeaningsUnitsAndFlagsStayInTheArchive() throws Exception {
        String fields =
                """
            {"code":"load","name":"额定载荷","type":"NUMBER","unit":"kW","searchable":true,"listable":true},
            {"code":"mode","name":"模式","type":"ENUM","options":[{"code":"A","name":"变频"}],"listable":true},
            {"code":"rating","name":"额定","type":"NUMBER","listable":true,"searchable":false},
            {"code":"rpm","name":"转速","type":"INTEGER","listable":false,"searchable":true}
            """;
        publish(original, 1, POWER + "," + fields);
        values(
                asset,
                original,
                """
            {"power":1,"load":2,"mode":"A","rating":3,"rpm":4}
            """);
        publish(
                current,
                2,
                POWER.replace("kW", "W")
                        + ","
                        + fields.replace("额定载荷", "校核载荷")
                                .replace("变频", "定速")
                                .replace("false", "true"));
        query(
                        """
            "columns":["power","load","mode","rating","rpm"]
            """)
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.total").value(1))
                .andExpect(jsonPath("$.items[0].values.length()").value(1))
                .andExpect(jsonPath("$.items[0].values.rating").value("3"));
        for (String key : List.of("power", "load", "rating"))
            query(
                            """
                "condition":{"all":[{"fact":"equipment.attr.%s","op":"gt","value":0}]}
                """
                                    .formatted(key))
                    .andExpect(status().isOk())
                    .andExpect(jsonPath("$.total").value(0));
        query(
                        """
            "condition":{"all":[{"fact":"equipment.attr.rpm","op":"eq","value":4}]}
            """)
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.total").value(1));
        parameters()
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.parameters[0].unit").value("kW"))
                .andExpect(jsonPath("$.parameters[1].name").value("额定载荷"));
    }

    @Test
    void separateSidesExactNumbersAndFalseAreNotReplacedByDefaults() throws Exception {
        publish(
                current,
                1,
                """
            {"code":"designPressure","name":"设计压力","unit":"MPa","type":"NUMBER","searchable":true,"listable":true,
             "paired":{"sides":[{"code":"shell","name":"壳程"},{"code":"tube","name":"管程"}]}},
            {"code":"variable","name":"变频","type":"BOOLEAN","searchable":true,"listable":true},
            {"code":"memo","name":"备注","type":"TEXT","searchable":true},
            {"code":"number","name":"序号","type":"INTEGER","listable":true},
            {"code":"doc","name":"附件","type":"FILE","listable":true,"searchable":true},
            {"code":"person","name":"人员","type":"REF_PERSON","listable":true},
            {"code":"privateNote","name":"内部","type":"TEXT"},
            {"code":"options","name":"多选","type":"ENUM","multiple":true,"options":[{"code":"A","name":"甲"}],"searchable":true}
            """);
        values(
                asset,
                current,
                """
            {"designPressure":{"shell":1.2500,"tube":9007199254740993.000100},"variable":false,
             "memo":"只供筛选","privateNote":"内部内容","unlisted":9,"doc":["hidden"]}
            """);
        var response =
                query(
                                """
            "columns":["designPressure.shell","designPressure.tube","variable"],
            "condition":{"all":[{"fact":"equipment.attr.designPressure.tube","op":"eq","value":9007199254740993.0001},
            {"fact":"equipment.attr.designPressure.shell","op":"between","value":[1.25,1.26]},
            {"fact":"equipment.attr.variable","op":"is_false"},{"fact":"equipment.attr.memo","op":"contains","value":"筛选"}]}
            """)
                        .andExpect(status().isOk())
                        .andExpect(jsonPath("$.fields.length()").value(5))
                        .andExpect(
                                jsonPath("$.items[0].values['designPressure.shell']")
                                        .value("1.2500"))
                        .andExpect(
                                jsonPath("$.items[0].values['designPressure.tube']")
                                        .value("9007199254740993.000100"))
                        .andExpect(jsonPath("$.items[0].values.variable").value("false"))
                        .andReturn()
                        .getResponse()
                        .getContentAsString(StandardCharsets.UTF_8);
        assertThat(response)
                .contains("设计压力（壳程）", "设计压力（管程）", "MPa")
                .doesNotContain(
                        "内部",
                        "附件",
                        "人员",
                        "多选",
                        "只供筛选",
                        "unlisted",
                        "hidden",
                        "attrs",
                        "definition");
        for (String bad :
                List.of(
                        "\"columns\":[\"memo\"]",
                        "\"sort\":[\"memo,asc\"]",
                        "\"columns\":[\"designPressure\"]",
                        "\"columns\":[\"unknown\"]",
                        "\"columns\":[\"person\"]",
                        "\"columns\":[\"doc\"]",
                        "\"sort\":[\"number,sideways\"]",
                        "\"history\":true",
                        "\"sort\":[\"unlisted,desc\"]",
                        "\"columns\":[\"records.history.memo\"]",
                        "\"columns\":[\"nozzles[].dn\"]",
                        "\"condition\":{\"all\":[{\"fact\":\"equipment.attr.number\",\"op\":\"eq\",\"value\":2}]}",
                        "\"condition\":{\"all\":[{\"fact\":\"equipment.attr.designPressure.tube\",\"op\":\"eq\",\"value\":\"1\"}]}",
                        "\"condition\":{\"all\":[{\"fact\":\"equipment.attr.unknown\",\"op\":\"eq\",\"value\":1}]}",
                        "\"condition\":{\"all\":[{\"fact\":\"equipment.attr.variable\",\"op\":\"gt\",\"value\":1}]}"))
            query(bad).andExpect(status().isBadRequest());
    }

    @Test
    void scopedSortAndCountAreComputedBeforeThePageEvenForMissingVersions() throws Exception {
        twoVersions();
        for (int i = 3; i <= 6; i++) {
            var id = UUID.randomUUID();
            pump(id, "EQ000000" + i, "新版泵", i == 4 ? "D-B" : "D-A");
            values(id, i == 6 ? null : current, i == 3 ? "{\"power\":2}" : "{\"power\":1}");
        }
        String sorted =
                """
            "columns":["power"],"sort":["power,asc"],"page":%d,"size":1
            """;
        var codes = List.of("EQ0000005", "EQ0000003", "EQ0000001", "EQ0000002", "EQ0000006");
        for (int i = 0; i < codes.size(); i++)
            query(sorted.formatted(i + 1))
                    .andExpect(status().isOk())
                    .andExpect(jsonPath("$.total").value(5))
                    .andExpect(jsonPath("$.items[0].equipment.equipCode").value(codes.get(i)));
        query(sorted.formatted(6))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.items").isEmpty())
                .andExpect(jsonPath("$.total").value(5));
        query(
                        """
            "q":"  新版泵 ","condition":{"all":[{"fact":"equipment.attr.power","op":"gte","value":1}]},
            "sort":["power,desc"],"page":2,"size":1
            """)
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.total").value(3))
                .andExpect(jsonPath("$.items[0].equipment.equipCode").value("EQ0000003"));
        query(
                        """
            "sort":["power,desc","outlet,asc"],"size":1
            """)
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.items[0].equipment.id").value(second.toString()));
    }

    @Test
    void discoveryRequiresALeafAndCannotReuseStaleVersionsOrPermissions() throws Exception {
        twoVersions();
        request(classification, "")
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.versionId").value(current.toString()))
                .andExpect(jsonPath("$.fields.length()").value(2))
                .andExpect(jsonPath("$.items[0].values").isEmpty());
        request(root, "").andExpect(status().isBadRequest());
        request(UUID.randomUUID(), "").andExpect(status().isNotFound());
        request(classification, ",\"columns\":[\"power\"]").andExpect(status().isBadRequest());
        request(classification, ",\"versionId\":\"" + original + "\",\"columns\":[\"power\"]")
                .andExpect(status().isConflict());
        query("\"locationId\":\"" + UUID.randomUUID() + "\"").andExpect(status().isForbidden());
        authzJdbc.update("update sys.attr_template set enabled=false where id=?", template);
        request(classification, "")
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.fields").isEmpty())
                .andExpect(jsonPath("$.total").value(2));
        query("\"columns\":[\"power\"]").andExpect(status().isConflict());
        authzJdbc.update(
                "update asset.equip_class set specialty_code='S-B' where id=?", classification);
        request(classification, "").andExpect(status().isNotFound());
        authzJdbc.update(
                "delete from sys.auth_role_permission where role_id=? and permission_code='asset:class:view'",
                role);
        request(classification, "").andExpect(status().isForbidden());
    }

    private ResultActions request(UUID id, String extra) throws Exception {
        return mockMvc.perform(
                post(SEARCH)
                        .session(session)
                        .with(csrf())
                        .contentType("application/json")
                        .content("{\"classId\":\"" + id + "\"" + extra + "}"));
    }

    @Test
    void scopedParameterWindowWithThirtyThousandPhysicalRows() throws Exception {
        twoVersions();
        int inserted =
                authzJdbc.update(
                        """
            insert into asset.equipment(equip_code,name,class_id,specialty_code,domain_code,owner_org_id,use_status,attr_version_id,attrs)
            select 'EQ'||lpad(n::text,7,'0'),'容量泵',?,'S-A','D-A',?,'SCRAPPED',
                   case when n%2=0 then ? else ? end,
                   jsonb_build_object('power',n%100) || case when n%2=0 then '{}'::jsonb else jsonb_build_object('outlet',n%3) end
            from generate_series(3,30000) n
            """,
                        classification, user.authorOrgId(), original, current);
        assertThat(inserted).isEqualTo(29998);
        for (int run = 1; run <= 3; run++) {
            long start = System.nanoTime();
            var page =
                    query(
                            """
                "columns":["power","outlet"],"sort":["power,desc"],
                "condition":{"all":[{"fact":"equipment.attr.power","op":"gte","value":50}]},"page":2,"size":20
                """);
            long elapsed = System.nanoTime() - start;
            page.andExpect(status().isOk())
                    .andExpect(jsonPath("$.total").value(15000))
                    .andExpect(jsonPath("$.items.length()").value(20))
                    .andExpect(jsonPath("$.items[0].values.power").value("99"))
                    .andExpect(jsonPath("$.items[0].equipment.equipCode").value("EQ0002099"));
            System.out.printf(
                    "W02 mockMvc rows=30000 matches=15000 run=%d micros=%d%n", run, elapsed / 1000);
        }
    }

    @Test
    void changedDictionaryTypeFieldTypeOrSideNameCannotRepurposeOldValues() throws Exception {
        authzJdbc.update(
                """
            insert into sys.cfg_dict_type(code,name,module_code)
            values('PUMP_ONE','泵材质','asset'),('PUMP_TWO','泵型式','asset')
            """);
        String source =
                """
            {"code":"part","name":"部件","type":"DICT","dictType":"PUMP_ONE","searchable":true,"listable":true},
            {"code":"speed","name":"转速","type":"INTEGER","listable":true},
            {"code":"p","name":"压力","type":"NUMBER","listable":true,"paired":{"sides":[{"code":"shell","name":"壳程"},{"code":"tube","name":"管程"}]}}
            """;
        publish(original, 1, source);
        values(
                asset,
                original,
                """
            {"part":"A","speed":1,"p":{"shell":12,"tube":5}}
            """);
        publish(
                current,
                2,
                source.replace("PUMP_ONE", "PUMP_TWO")
                        .replace("INTEGER", "NUMBER")
                        .replace("壳程", "入口"));
        query(
                        """
            "columns":["part","speed","p.shell","p.tube"]
            """)
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.items[0].values.length()").value(1))
                .andExpect(jsonPath("$.items[0].values['p.tube']").value("5"));
        query(
                        """
            "condition":{"all":[{"fact":"equipment.attr.part","op":"ne","value":"B"}]}
            """)
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.total").value(0));
    }

    @Test
    void typedDatesEnumsAndLiteralTextUseThePublishedSelection() throws Exception {
        publish(
                current,
                1,
                """
            {"code":"seal","name":"密封型式","type":"ENUM","options":[{"code":"M","name":"机械"}],"listable":true,"searchable":true},
            {"code":"at","name":"时间","type":"DATETIME","searchable":true,"listable":true},
            {"code":"built","name":"出厂日","type":"DATE","searchable":true},
            {"code":"text","name":"说明","type":"TEXTAREA","searchable":true}
            """);
        values(
                asset,
                current,
                """
           {"seal":"M","built":"2026-06-12","at":"2026-06-12T08:01:00.000000123+08:00","text":"A_%=B"}
           """);
        pump(second, "EQ0000002", "异常存储", "D-A");
        values(
                second,
                current,
                """
           {"seal":"X","built":"2026-02-31","at":"不是时间","text":5}
           """);
        query(
                        """
            "columns":["seal","at"],"sort":["at,desc"],
            "condition":{"all":[{"fact":"equipment.attr.seal","op":"in","value":["M"]},
            {"fact":"equipment.attr.text","op":"starts_with","value":"A_%"},
            {"fact":"equipment.attr.built","op":"before","value":"2026-06-13"},
            {"fact":"equipment.attr.at","op":"between","value":["2026-06-12T00:01:00.000000123Z","2026-06-12T00:01:00.000000123Z"]}]}
            """)
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.total").value(1))
                .andExpect(jsonPath("$.items[0].values.seal").value("M"));
        query(
                        """
            "columns":["at","seal"],"sort":["at,asc"]
            """)
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.total").value(2))
                .andExpect(jsonPath("$.items[1].values").isEmpty());
        query(
                        """
            "condition":{"all":[{"fact":"equipment.attr.seal","op":"eq","value":"X"}]}
            """)
                .andExpect(status().isBadRequest());
        for (var input :
                List.of(
                        "\"size\":501",
                        "\"page\":1.5",
                        "\"page\":0",
                        "\"page\":1,\"page\":2",
                        "\"q\":\"" + "x".repeat(201) + "\""))
            query(input).andExpect(status().isBadRequest());
    }

    @Test
    void onlyVisiblePositionsContributeToClassCountAndPage() throws Exception {
        twoVersions();
        grantUserPermission(user.authorUserId(), "asset:location:view");
        authzJdbc.update(
                """
            insert into sys.auth_scope_rule(role_id,access,doc_types,org_scope,specialty_scope)
            values(?,'READ',ARRAY['ASSET_LOCATION']::varchar(40)[],'SELF_ORG','ALL')
            """,
                role);
        var unit = UUID.randomUUID();
        var tag = UUID.randomUUID();
        authzJdbc.update(
                """
            insert into asset.location(id,parent_id,path,depth,node_type,code,tag_no,name,effective_owner_org_id)
            values(?,null,?,1,'UNIT','U-W02',null,'装置',?),(?,?,?,2,'TAG','T-W02','P-51','位号',?)
            """,
                unit,
                "/" + unit + "/",
                user.authorOrgId(),
                tag,
                unit,
                "/" + unit + "/" + tag + "/",
                user.authorOrgId());
        authzJdbc.update(
                "update asset.equipment set location_id=?,tag_no='P-51' where id=?", tag, asset);
        session = login(user.authorUsername(), user.authorPassword());
        String filter =
                """
            "q":"p-51","locationId":"%s","columns":["power"],"condition":{"all":[{"fact":"equipment.attr.power","op":"eq","value":10}]}
            """
                        .formatted(unit);
        query(filter)
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.total").value(1))
                .andExpect(jsonPath("$.items[0].equipment.id").value(asset.toString()));
        authzJdbc.update(
                "update asset.location set effective_owner_org_id=? where id=?",
                organizationId(user.approverUserId()),
                tag);
        query(filter).andExpect(status().isOk()).andExpect(jsonPath("$.total").value(0));
        query(filter.replace(unit.toString(), tag.toString())).andExpect(status().isNotFound());
    }

    @Test
    void genericBindingKeepsTheBaseRowButCannotInterpretAnUnrelatedVersion() throws Exception {
        twoVersions();
        authzJdbc.update("update sys.attr_template set target_ref=null where id=?", template);
        query("\"columns\":[\"power\"]")
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.items[0].values.power").value("10.00"));
        authzJdbc.update(
                "update sys.attr_template set target_ref=? where id=?",
                UUID.randomUUID().toString(),
                template);
        request(classification, "")
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.fields").isEmpty())
                .andExpect(jsonPath("$.total").value(2));
        assertThat(
                        authzJdbc.queryForObject(
                                "select version from asset.equipment where id=?",
                                Integer.class,
                                asset))
                .isEqualTo(7);
        parameters().andExpect(status().isOk()).andExpect(jsonPath("$.parameters").isEmpty());
    }
}
