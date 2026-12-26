package com.plant.eam.config.scenario;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.tuple;

import com.plant.eam.common.security.UserPrincipal;
import com.plant.eam.config.api.NumberRuleView;
import com.plant.eam.config.api.NumberingApi;
import com.plant.eam.config.app.ConfigPackageService.PackageDiffEntry;
import com.plant.eam.config.app.ConfigPackageService.PreviewResult;
import com.plant.eam.config.scenario.AC_CFG_002_NumberSequenceAtomicityTest.ClockTestConfiguration;
import com.plant.eam.config.scenario.AC_CFG_002_NumberSequenceAtomicityTest.MutableClock;
import com.plant.eam.config.spi.ConfigChangeType;
import com.plant.eam.config.spi.ConfigItem;
import com.plant.eam.config.spi.ConfigPackageStorage;
import com.plant.eam.config.web.ConfigPackageController;
import com.plant.eam.config.web.ConfigPackageController.PackageApplyRequest;
import com.plant.eam.config.web.ConfigPackageController.PackagePreviewRequest;
import com.plant.eam.config.web.NumberRuleController;
import com.plant.eam.config.web.NumberRuleController.NumberRuleRequest;
import com.plant.eam.support.DemoIntegrationTest;
import com.plant.eam.support.DemoScenarioSupport;
import java.time.Instant;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.ApplicationRunner;
import org.springframework.boot.DefaultApplicationArguments;
import org.springframework.context.ApplicationContext;
import org.springframework.context.annotation.Import;
import org.springframework.core.io.ClassPathResource;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.transaction.annotation.Transactional;

@DemoIntegrationTest
@Import(ClockTestConfiguration.class)
@Transactional
@DisplayName("AC-CFG-002 新厂建档设备编码和变动单号（AC-ASSET-003、004 前置）")
class AC_CFG_002_EquipmentNumberDefaultsTest extends DemoScenarioSupport {
    private static final String EQUIPMENT = "ASSET_EQUIP_CODE";
    private static final String CHANGE = "EQUIP_CHANGE";
    private static final String SECTION = "number-rule";

    @Autowired private NumberingApi numbers;
    @Autowired private NumberRuleController rules;
    @Autowired private ConfigPackageController packages;
    @Autowired private ConfigPackageStorage storage;
    @Autowired private MutableClock time;
    @Autowired private ApplicationContext context;

    @BeforeEach
    void prepare() {
        time.setInstant(Instant.parse("2026-12-31T23:59:59+08:00"));
        var principal =
                new UserPrincipal(
                        UUID.randomUUID(),
                        null,
                        null,
                        "test-operator",
                        false,
                        List.of("sys:package:import", "sys:config:edit"));
        var security = SecurityContextHolder.createEmptyContext();
        security.setAuthentication(
                UsernamePasswordAuthenticationToken.authenticated(
                        principal, null, principal.getAuthorities()));
        SecurityContextHolder.setContext(security);
    }

    @AfterEach
    void clearOperator() {
        SecurityContextHolder.clearContext();
    }

    @Test
    @DisplayName("AC-CFG-002 启动只预置设备编码，预览不占号，跨年续编七位流水")
    void builtinAcrossYears() throws Exception {
        var equipment =
                new NumberRuleView(
                        EQUIPMENT,
                        "设备编码",
                        List.of(
                                Map.of("type", "TEXT", "value", "EQ"),
                                Map.of("type", "SEQ", "width", 7, "reset", "NONE")),
                        null,
                        true,
                        0);
        assertThat(rules.list()).containsExactly(equipment);
        var file = defaults(EQUIPMENT);
        var preview = packages.preview(file);
        assertThat(preview.diff())
                .extracting(PackageDiffEntry::changeType)
                .containsExactly(ConfigChangeType.SAME);
        assertThat(numbers.preview(EQUIPMENT, Map.of())).isEqualTo("EQ0000001");
        assertThat(numbers.next(EQUIPMENT, Map.of())).isEqualTo("EQ0000001");
        packages.apply(preview.id(), new PackageApplyRequest(Map.of(SECTION, List.of(EQUIPMENT))));
        assertThat(rules.list()).containsExactly(equipment);
        assertThat(numbers.next(EQUIPMENT, Map.of())).isEqualTo("EQ0000002");
        time.setInstant(Instant.parse("2027-01-01T00:00:00+08:00"));
        assertThat(numbers.next(EQUIPMENT, Map.of())).isEqualTo("EQ0000003");
    }

    @Test
    @DisplayName("AC-CFG-002 设备变动按包新增，重复应用不回拨，跨年从 0001 起编")
    void changeAcrossYears() throws Exception {
        var file = defaults(CHANGE);
        var first = packages.preview(file);
        assertThat(first.diff())
                .extracting(PackageDiffEntry::changeType)
                .containsExactly(ConfigChangeType.NEW);
        assertThat(rules.list()).extracting(NumberRuleView::code).doesNotContain(CHANGE);
        var selection = missing(first);
        packages.apply(first.id(), selection);
        var saved = rules.list();
        assertThat(saved)
                .contains(
                        new NumberRuleView(
                                CHANGE,
                                "设备变动",
                                List.of(
                                        Map.of("type", "TEXT", "value", "BD-"),
                                        Map.of("type", "DATE", "format", "yyyy"),
                                        Map.of("type", "TEXT", "value", "-"),
                                        Map.of("type", "SEQ", "width", 4, "reset", "YEAR")),
                                null,
                                true,
                                0));
        assertThat(numbers.preview(CHANGE, Map.of())).isEqualTo("BD-2026-0001");
        assertThat(numbers.next(CHANGE, Map.of())).isEqualTo("BD-2026-0001");
        var again = packages.preview(file);
        assertThat(again.diff())
                .extracting(PackageDiffEntry::changeType)
                .containsExactly(ConfigChangeType.SAME);
        packages.apply(again.id(), selection);
        assertThat(rules.list()).isEqualTo(saved);
        assertThat(numbers.next(CHANGE, Map.of())).isEqualTo("BD-2026-0002");
        time.setInstant(Instant.parse("2027-01-01T00:00:00+08:00"));
        assertThat(numbers.next(CHANGE, Map.of())).isEqualTo("BD-2027-0001");
        assertThat(numbers.next(CHANGE, Map.of())).isEqualTo("BD-2027-0002");
    }

    @Test
    @DisplayName("AC-CFG-002 重启及补缺保留企业改名和流水，只新增缺少的变动规则")
    void fillMissingOnly() throws Exception {
        assertThat(rules.list()).extracting(NumberRuleView::code).containsExactly(EQUIPMENT);
        var initial = rules.list().getFirst();
        var renamed =
                rules.update(
                        EQUIPMENT,
                        new NumberRuleRequest(
                                EQUIPMENT, "本厂设备编码", initial.segments(), true, initial.version()));
        assertThat(numbers.next(EQUIPMENT, Map.of())).isEqualTo("EQ0000001");
        context.getBean("builtinNumberRuleLoader", ApplicationRunner.class)
                .run(new DefaultApplicationArguments());
        assertThat(rules.list()).containsExactly(renamed);
        var file = defaults(EQUIPMENT, CHANGE);
        var first = packages.preview(file);
        assertThat(first.diff())
                .extracting(PackageDiffEntry::code, PackageDiffEntry::changeType)
                .containsExactlyInAnyOrder(
                        tuple(EQUIPMENT, ConfigChangeType.MODIFIED),
                        tuple(CHANGE, ConfigChangeType.NEW));
        packages.apply(first.id(), missing(first));
        assertThat(rules.list()).hasSize(2).contains(renamed);
        assertThat(numbers.next(EQUIPMENT, Map.of())).isEqualTo("EQ0000002");
        assertThat(numbers.next(CHANGE, Map.of())).isEqualTo("BD-2026-0001");
    }

    private static PackageApplyRequest missing(PreviewResult preview) {
        var codes =
                preview.diff().stream()
                        .filter(d -> d.changeType() == ConfigChangeType.NEW)
                        .map(PackageDiffEntry::code)
                        .toList();
        return new PackageApplyRequest(Map.of(SECTION, codes));
    }

    private PackagePreviewRequest defaults(String... codes) throws Exception {
        var source = new ClassPathResource("db/seed/default/config/number-rules.json");
        var all = objectMapper.readValue(source.getContentAsByteArray(), ConfigItem[].class);
        var selected = Arrays.stream(all).filter(i -> List.of(codes).contains(i.code())).toList();
        assertThat(selected).extracting(ConfigItem::code).containsExactlyInAnyOrder(codes);
        assertThat(selected)
                .allSatisfy(i -> assertThat(i.content()).containsEntry("enabled", true));
        byte[] data =
                AC_CFG_004_ConfigPackageDraftImportTest.packageBytes(
                        SECTION,
                        "number-rule/number-rules.json",
                        selected.size(),
                        objectMapper.writeValueAsBytes(selected));
        return new PackagePreviewRequest(storage.store(data, "equipment-numbers.zip"));
    }
}
