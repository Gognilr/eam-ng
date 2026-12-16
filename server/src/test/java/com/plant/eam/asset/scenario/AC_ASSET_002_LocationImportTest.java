package com.plant.eam.asset.scenario;

import static org.assertj.core.api.Assertions.*;

import com.plant.eam.authz.support.AuthzScenarioSupport;
import com.plant.eam.common.imports.*;
import com.plant.eam.common.security.UserPrincipal;
import com.plant.eam.support.DemoIntegrationTest;
import java.util.*;
import org.junit.jupiter.api.*;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.transaction.annotation.Transactional;

@DemoIntegrationTest
@Transactional
@DisplayName("AC-ASSET-002 T04/T08：位置导入的层级、属地、位号与关系边界（定义入口）")
class AC_ASSET_002_LocationImportTest extends AuthzScenarioSupport {
    @Autowired List<ImportDef> definitions;

    private UUID actor;
    private UUID owner;
    private String ownerName;
    private ImportDef locations;
    private ImportDef machines;

    @BeforeEach
    void setUp() {
        var users = createDemoUsers();
        actor = users.authorUserId();
        owner = users.authorOrgId();
        var role = authorRoleId(users);
        ownerName = orgName(owner);
        var permissions =
                List.of(
                        "asset:location:view",
                        "asset:location:edit",
                        "asset:location:owner",
                        "sys:org:view");
        for (var permission : permissions) {
            authzJdbc.update(
                    "insert into sys.auth_role_permission(role_id,permission_code) values(?,?)",
                    role,
                    permission);
        }
        authzJdbc.update(
                "insert into sys.auth_scope_rule(id,role_id,access,doc_types,org_scope,specialty_scope,domain_scope,version) values(?,?,'WRITE',ARRAY['ASSET_LOCATION','ORG_UNIT']::varchar(40)[],'SELF_ORG','ALL','ALL',0)",
                UUID.randomUUID(),
                role);
        var principal =
                new UserPrincipal(
                        actor, personId(actor), owner, users.authorUsername(), false, permissions);
        SecurityContextHolder.getContext()
                .setAuthentication(
                        UsernamePasswordAuthenticationToken.authenticated(
                                principal, null, principal.getAuthorities()));
        locations = definition("T04_LOCATION");
        machines = definition("T08_MACHINE_RELATION");
    }

    private String orgName(UUID id) {
        return authzJdbc.queryForObject(
                "select name from sys.org_unit where id=?", String.class, id);
    }

    private ImportDef definition(String code) {
        return definitions.stream().filter(d -> code.equals(d.code())).findFirst().orElseThrow();
    }

    @AfterEach
    void clear() {
        SecurityContextHolder.clearContext();
    }

    private ImportContext context(ImportDef definition, List<ImportRow> rows, boolean confirming) {
        Map<String, Object> refs = new HashMap<>();
        refs.put("confirming", confirming);
        refs.put("jobId", UUID.randomUUID());
        refs.putAll(definition.prepareReferences(rows, new ImportContext(Map.of(), actor, refs)));
        return new ImportContext(Map.of(), actor, refs);
    }

    private ImportRow row(int number, String... pairs) {
        Map<String, Object> map = new LinkedHashMap<>();
        for (int i = 0; i < pairs.length; i += 2) map.put(pairs[i], pairs[i + 1]);
        return new ImportRow(0, "data", number, map);
    }

    private ImportRow root() {
        return row(
                3,
                "locationCode",
                "ROOT-04",
                "nodeType",
                "SITE",
                "name",
                "测试厂区",
                "ownerName",
                ownerName,
                "inspectionPoint",
                "false",
                "sort",
                "0",
                "tagSource",
                "DESIGN");
    }

    private ImportRow tag(int line, String code, String tagNo, String parent) {
        return row(
                line,
                "locationCode",
                code,
                "nodeType",
                "TAG",
                "name",
                "试验主机",
                "tagNo",
                tagNo,
                "parentCode",
                parent,
                "inspectionPoint",
                "true",
                "tagSource",
                "DESIGN",
                "sort",
                "10");
    }

    private ImportRow attachment() {
        return row(
                5,
                "locationCode",
                "M-04",
                "nodeType",
                "SUB_TAG",
                "name",
                "试验电机",
                "tagNo",
                "M-04",
                "parentCode",
                "P-04",
                "inspectionPoint",
                "false",
                "tagSource",
                "DESIGN",
                "sort",
                "20",
                "relationType",
                "DRIVER",
                "description",
                "原描述");
    }

    private List<UpsertResult> apply(ImportDef definition, List<ImportRow> rows) {
        var preview = context(definition, rows, false);
        var expected = rows.stream().map(r -> definition.validate(r, preview)).toList();
        assertThat(expected).allSatisfy(result -> assertThat(result.errors()).isEmpty());
        var confirm = context(definition, rows, true);
        List<UpsertResult> written = new ArrayList<>();
        for (int i = 0; i < rows.size(); i++) {
            var row = rows.get(i);
            assertThat(definition.validate(row, confirm)).isEqualTo(expected.get(i));
            var result = definition.upsert(row, confirm);
            assertThat(result.action()).isEqualTo(expected.get(i).action());
            written.add(result);
        }
        return written;
    }

    @Test
    void orderedCreationAndReadbackKeepOwnerAndIdentity() {
        var rows = List.of(root(), tag(4, "P-04", "P-04", "ROOT-04"), attachment());
        var created = apply(locations, rows);
        assertThat(created).allMatch(UpsertResult::created);
        assertThat(
                        authzJdbc.queryForObject(
                                "select effective_owner_org_id from asset.location where id=?",
                                UUID.class,
                                created.getLast().id()))
                .isEqualTo(owner);
        var repeated = apply(locations, rows);
        assertThat(repeated).allMatch(UpsertResult::replayed);
        assertThat(repeated)
                .extracting(UpsertResult::id)
                .containsExactlyElementsOf(created.stream().map(UpsertResult::id).toList());
        assertThat(
                        authzJdbc.queryForObject(
                                "select version from asset.location where id=?",
                                Integer.class,
                                created.getLast().id()))
                .isZero();
    }

    @Test
    void missingOrLateParentInvalidTagAndCollisionDoNotCreateNodes() {
        var first = tag(3, "P-04", "P-04", "ROOT-04");
        var later = new ImportRow(0, "data", 4, root().values());
        var rows = List.of(first, later);
        assertThat(locations.validate(first, context(locations, rows, false)).valid()).isFalse();
        apply(locations, List.of(root(), tag(4, "P-04", "P-04", "ROOT-04")));
        for (String value : List.of("P-04", " p-04", "P-04 ", "p-04", "P 04")) {
            var bad = tag(5, "DUP", value, "ROOT-04");
            assertThat(locations.validate(bad, context(locations, List.of(bad), false)).valid())
                    .isFalse();
        }
        assertThat(locations.duplicateKeys(first, context(locations, rows, false)))
                .containsAnyElementsOf(
                        locations.duplicateKeys(
                                tag(4, "OTHER", "P-04", "ROOT-04"),
                                context(locations, rows, false)));
        assertThat(
                        authzJdbc.queryForObject(
                                "select count(*) from asset.location where code='DUP'",
                                Integer.class))
                .isZero();
    }

    @Test
    void foreignAndMissingOwnerFailWithSameError() {
        var foreign = orgName(createDemoUsers().authorOrgId());
        var original = root();
        var errors = new ArrayList<List<ImportFieldError>>();
        for (String name : List.of(foreign, "不存在的属地单位")) {
            var values = new HashMap<>(original.values());
            values.put("ownerName", name);
            var row = new ImportRow(0, "data", 3, values);
            errors.add(locations.validate(row, context(locations, List.of(row), false)).errors());
        }
        assertThat(errors.getFirst()).isNotEmpty().isEqualTo(errors.getLast());
    }

    @Test
    void onlyExistingAttachmentMayChangeRelationAndVersion() {
        var rows =
                List.of(
                        root(),
                        tag(4, "P-04", "P-04", "ROOT-04"),
                        attachment(),
                        tag(6, "P-05", "P-05", "ROOT-04"));
        var created = apply(locations, rows);
        for (var invalid :
                List.of(
                        row(
                                3,
                                "parentTag",
                                "P-05",
                                "childTag",
                                "M-04",
                                "relationType",
                                "ATTACHED",
                                "version",
                                "0"),
                        row(
                                3,
                                "parentTag",
                                "P-04",
                                "childTag",
                                "P-05",
                                "relationType",
                                "ATTACHED",
                                "version",
                                "0"),
                        row(
                                3,
                                "parentTag",
                                "P-04",
                                "childTag",
                                "M-04",
                                "relationType",
                                "ATTACHED",
                                "version",
                                "9"),
                        row(
                                3,
                                "parentTag",
                                "P-04",
                                "childTag",
                                "M-04",
                                "relationType",
                                "ATTACHED"))) {
            assertThat(
                            machines.validate(invalid, context(machines, List.of(invalid), false))
                                    .valid())
                    .isFalse();
        }
        var relation =
                row(
                        3,
                        "parentTag",
                        "P-04",
                        "childTag",
                        "M-04",
                        "relationType",
                        "辅机",
                        "version",
                        "0");
        var result = apply(machines, List.of(relation)).getFirst();
        assertThat(result.id()).isEqualTo(created.get(2).id());
        assertThat(result.action()).isEqualTo("UPDATED");
        var child =
                authzJdbc.queryForMap(
                        "select parent_id,relation_type,description,version from asset.location where id=?",
                        result.id());
        assertThat(child)
                .containsEntry("parent_id", created.get(1).id())
                .containsEntry("relation_type", "AUXILIARY")
                .containsEntry("description", "原描述")
                .containsEntry("version", 1);
        var unchanged =
                row(3, "parentTag", "P-04", "childTag", "M-04", "relationType", "AUXILIARY");
        assertThat(apply(machines, List.of(unchanged)).getFirst().replayed()).isTrue();
    }

    @Test
    void updateOfParentAndCreationOfChildUseProjectedVersionWithoutChangingOwner() {
        var parent = apply(locations, List.of(root())).getFirst();
        var current = new HashMap<>(root().values());
        current.put("description", "更新描述");
        var unversioned = new ImportRow(0, "data", 3, current);
        assertThat(
                        locations
                                .validate(
                                        unversioned,
                                        context(locations, List.of(unversioned), false))
                                .valid())
                .isFalse();
        current.put("version", 0);
        var update = new ImportRow(0, "data", 3, current);
        var result = apply(locations, List.of(update, tag(4, "P-04", "P-04", "ROOT-04")));
        assertThat(result).extracting(UpsertResult::action).containsExactly("UPDATED", "CREATED");
        assertThat(result.getFirst().id()).isEqualTo(parent.id());
        assertThat(
                        authzJdbc.queryForObject(
                                "select effective_owner_org_id from asset.location where id=?",
                                UUID.class,
                                result.getLast().id()))
                .isEqualTo(owner);
        assertThat(
                        authzJdbc.queryForObject(
                                "select count(*) from asset.location_owner_hist where location_id=?",
                                Integer.class,
                                parent.id()))
                .isZero();
    }

    @Test
    void parentDriftChangesBindingAndChangingParentIsRejected() {
        var parent = apply(locations, List.of(root())).getFirst();
        var tag = tag(4, "P-04", "P-04", "ROOT-04");
        var preview = locations.validate(tag, context(locations, List.of(tag), false));
        assertThat(preview.valid()).isTrue();
        authzJdbc.update("update asset.location set version=version+1 where id=?", parent.id());
        var confirm = locations.validate(tag, context(locations, List.of(tag), true));
        assertThat(confirm.binding()).isNotEqualTo(preview.binding());
        apply(locations, List.of(tag, tag(5, "P-05", "P-05", "ROOT-04")));
        var move = tag(4, "P-04", "P-04", "P-05");
        assertThat(locations.validate(move, context(locations, List.of(move), false)).valid())
                .isFalse();
    }
}
