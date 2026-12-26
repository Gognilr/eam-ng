package com.plant.eam.config.scenario;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.assertj.core.api.Assertions.tuple;

import com.plant.eam.common.api.BizException;
import com.plant.eam.common.security.UserPrincipal;
import com.plant.eam.config.api.DictionaryApi;
import com.plant.eam.config.api.DictionaryItemView;
import com.plant.eam.config.app.ConfigPackageService.PackageDiffEntry;
import com.plant.eam.config.app.ConfigPackageService.PreviewResult;
import com.plant.eam.config.spi.ConfigApplyMode;
import com.plant.eam.config.spi.ConfigChangeType;
import com.plant.eam.config.spi.ConfigContributor;
import com.plant.eam.config.spi.ConfigItem;
import com.plant.eam.config.spi.ConfigPackageStorage;
import com.plant.eam.config.web.ConfigPackageController;
import com.plant.eam.config.web.ConfigPackageController.PackageApplyRequest;
import com.plant.eam.config.web.ConfigPackageController.PackagePreviewRequest;
import com.plant.eam.config.web.DictionaryController;
import com.plant.eam.config.web.DictionaryController.CreateDictionaryItemRequest;
import com.plant.eam.config.web.DictionaryController.UpdateDictionaryItemRequest;
import com.plant.eam.support.DemoIntegrationTest;
import com.plant.eam.support.DemoScenarioSupport;
import java.io.ByteArrayOutputStream;
import java.security.MessageDigest;
import java.time.OffsetDateTime;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.core.io.ClassPathResource;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.transaction.annotation.Transactional;

@DemoIntegrationTest
@Transactional
@DisplayName("AC-CFG-001 计量单位默认包（AC-ATTR-004、AC-ATTR-005 单位引用前置）")
class AC_CFG_001_UnitDefaultsTest extends DemoScenarioSupport {
    private static final String TYPE = "UNIT";
    private static final String ROOT = "db/seed/default/";

    @Autowired private List<ConfigContributor> contributors;
    @Autowired private ConfigPackageStorage storage;
    @Autowired private ConfigPackageController packages;
    @Autowired private DictionaryController dictionaries;
    @Autowired private DictionaryApi references;

    @BeforeEach
    void operator() {
        var principal =
                new UserPrincipal(
                        UUID.randomUUID(),
                        null,
                        null,
                        "test-operator",
                        false,
                        List.of("sys:package:import", "sys:dict:edit"));
        var context = SecurityContextHolder.createEmptyContext();
        context.setAuthentication(
                UsernamePasswordAuthenticationToken.authenticated(
                        principal, null, principal.getAuthorities()));
        SecurityContextHolder.setContext(context);
    }

    @AfterEach
    void clearOperator() {
        SecurityContextHolder.clearContext();
    }

    @Test
    @DisplayName("AC-CFG-001 预览不入库，27 个符号和量纲逐项可引用，重复应用不改变记录")
    void applyAndRepeat() throws Exception {
        var file = unitPackage();
        var first = packages.preview(file);
        assertThat(first.counts()).containsExactly(Map.entry("dictionary", 27));
        assertThat(first.diff()).hasSize(27).allMatch(d -> d.changeType() == ConfigChangeType.NEW);
        assertThat(dictionaries.items(TYPE)).isEmpty();
        var selection = missingItems(first);
        packages.apply(first.id(), selection);
        var saved = dictionaries.items(TYPE);
        assertThat(saved)
                .allMatch(i -> !i.builtin() && i.enabled() && i.parentCode() == null)
                .extracting(i -> i.code(), i -> i.name(), i -> i.extra().get("dimension"))
                .containsExactly(
                        tuple("kW", "千瓦", "POWER"),
                        tuple("V", "伏特", "VOLTAGE"),
                        tuple("A", "安培", "CURRENT"),
                        tuple("r/min", "转每分", "ROTATIONAL_SPEED"),
                        tuple("MPa", "兆帕", "PRESSURE"),
                        tuple("kPa", "千帕", "PRESSURE"),
                        tuple("℃", "摄氏度", "TEMPERATURE"),
                        tuple("m³/h", "立方米每小时", "VOLUME_FLOW"),
                        tuple("t/h", "吨每小时", "MASS_FLOW"),
                        tuple("mm", "毫米", "LENGTH"),
                        tuple("m", "米", "LENGTH"),
                        tuple("m²", "平方米", "AREA"),
                        tuple("m³", "立方米", "VOLUME"),
                        tuple("kg", "千克", "MASS"),
                        tuple("t", "吨", "MASS"),
                        tuple("L", "升", "VOLUME"),
                        tuple("%", "百分比", "RATIO"),
                        tuple("ppm", "百万分比", "CONCENTRATION"),
                        tuple("%LEL", "爆炸下限百分比", "LEL_RATIO"),
                        tuple("h", "小时", "TIME"),
                        tuple("d", "天", "TIME"),
                        tuple("Hz", "赫兹", "FREQUENCY"),
                        tuple("mm/s", "毫米每秒", "SPEED"),
                        tuple("台", "台", "COUNT"),
                        tuple("套", "套", "COUNT"),
                        tuple("个", "个", "COUNT"),
                        tuple("件", "件", "COUNT"));
        for (var item : saved) {
            var reference = references.item(TYPE, item.code()).orElseThrow();
            assertThat(reference.name()).isEqualTo(item.name());
            assertThat(reference.extra()).isEqualTo(item.extra());
        }
        assertThat(references.item(TYPE, "KW")).isEmpty();
        assertThat(references.item(TYPE, "m3/h")).isEmpty();
        var again = packages.preview(file);
        assertThat(again.diff()).hasSize(27).allMatch(d -> d.changeType() == ConfigChangeType.SAME);
        packages.apply(again.id(), selection);
        assertThat(dictionaries.items(TYPE)).isEqualTo(saved);
    }

    @Test
    @DisplayName("AC-CFG-001 补缺只勾选 25 项，保留已改名和停用的单位及其量纲")
    void fillMissingOnly() throws Exception {
        var file = unitPackage();
        var first = packages.preview(file);
        packages.apply(
                first.id(),
                new PackageApplyRequest(Map.of("dictionary", List.of("UNIT/kW", "UNIT/r/min"))));
        var power = dictionaries.items(TYPE).getFirst();
        dictionaries.update(
                TYPE,
                "kW",
                new UpdateDictionaryItemRequest(
                        "本厂千瓦",
                        null,
                        power.sort(),
                        null,
                        power.extra(),
                        true,
                        null,
                        power.version()));
        dictionaries.disable(TYPE, "r/min");
        var preserved = dictionaries.items(TYPE);
        assertThat(preserved).hasSize(2);
        var preview = packages.preview(file);
        assertThat(preview.diff())
                .filteredOn(d -> d.changeType() == ConfigChangeType.MODIFIED)
                .extracting(PackageDiffEntry::code)
                .containsExactlyInAnyOrder("UNIT/kW", "UNIT/r/min");
        var missing = missingItems(preview);
        assertThat(missing.selectedItems().get("dictionary")).hasSize(25);
        packages.apply(preview.id(), missing);
        assertThat(dictionaries.items(TYPE)).hasSize(27).containsAll(preserved);
        assertThat(references.item(TYPE, "kW")).map(DictionaryItemView::name).contains("本厂千瓦");
        assertThat(references.item(TYPE, "r/min")).isEmpty();
        assertThat(references.item(TYPE, "m³/h")).map(DictionaryItemView::name).contains("立方米每小时");
    }

    @Test
    @DisplayName("AC-CFG-001 配置包保留混合大小写，手工新增仍受原编码约束")
    void mixedCaseSymbol() {
        assertThatThrownBy(
                        () ->
                                dictionaries.create(
                                        TYPE,
                                        new CreateDictionaryItemRequest(
                                                "kW", "千瓦", null, 0, null, Map.of(), null)))
                .isInstanceOfSatisfying(
                        BizException.class, e -> assertThat(e.code()).isEqualTo("CFG-005"));
        assertThatCode(() -> applyItem(TYPE, "kW", "kW")).doesNotThrowAnyException();
        assertThat(references.item(TYPE, "kW")).isPresent();
    }

    @Test
    @DisplayName("AC-CFG-001 斜杠属于原单位符号，完整编码必须和内容相符")
    void slashSymbol() {
        assertThatThrownBy(() -> applyItem(TYPE, "r/min", "r"))
                .isInstanceOfSatisfying(
                        BizException.class, e -> assertThat(e.code()).isEqualTo("CFG-007"));
        assertThatCode(() -> applyItem(TYPE, "r/min", "r/min")).doesNotThrowAnyException();
        assertThat(references.item(TYPE, "r/min")).isPresent();
        assertThat(references.item(TYPE, "r")).isEmpty();
    }

    @Test
    @DisplayName("AC-CFG-001 外来拼写、额外斜杠及其他字典不能借用单位例外")
    void rejectUnknownSymbols() {
        assertThatThrownBy(() -> applyItem(TYPE, "kw", "kw"))
                .isInstanceOfSatisfying(
                        BizException.class, e -> assertThat(e.code()).isEqualTo("CFG-005"));
        assertThatThrownBy(() -> applyItem(TYPE, "r//min", "r//min"))
                .isInstanceOfSatisfying(
                        BizException.class, e -> assertThat(e.code()).isEqualTo("CFG-007"));
        assertThatThrownBy(() -> applyItem("OTHER", "r/min", "r/min"))
                .isInstanceOfSatisfying(
                        BizException.class, e -> assertThat(e.code()).isEqualTo("CFG-007"));
        assertThat(dictionaries.items(TYPE)).isEmpty();
    }

    private void applyItem(String type, String symbol, String code) {
        var item =
                new ConfigItem(
                        type + "/" + symbol, "测试单位", Map.of("typeCode", type, "code", code), null);
        contributors.stream()
                .filter(c -> c.section().equals("dictionary"))
                .findFirst()
                .orElseThrow()
                .apply(List.of(item), ConfigApplyMode.ADD_AND_UPDATE);
    }

    private static PackageApplyRequest missingItems(PreviewResult preview) {
        var codes =
                preview.diff().stream()
                        .filter(d -> d.changeType() == ConfigChangeType.NEW)
                        .map(PackageDiffEntry::code)
                        .toList();
        return new PackageApplyRequest(Map.of("dictionary", codes));
    }

    private PackagePreviewRequest unitPackage() throws Exception {
        var resource = new ClassPathResource(ROOT + "config/dict/UNIT.json");
        assertThat(resource.exists()).as("09 §7 默认包应含 %s", resource.getPath()).isTrue();
        byte[] data = resource.getContentAsByteArray();
        var seed = new ClassPathResource(ROOT + "manifest.json");
        String version =
                objectMapper
                        .readTree(seed.getContentAsByteArray())
                        .required("seedVersion")
                        .asString();
        String path = "dictionary/dicts.json";
        String hash = HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(data));
        var manifest =
                Map.of(
                        "sourceEnv", "TEST",
                        "exportedAt", OffsetDateTime.now(clock).toString(),
                        "systemVersion", version,
                        "counts", Map.of("dictionary", objectMapper.readTree(data).size()),
                        "checksums", Map.of(path, hash));
        var bytes = new ByteArrayOutputStream();
        try (var zip = new ZipOutputStream(bytes)) {
            zip.putNextEntry(new ZipEntry("manifest.json"));
            zip.write(objectMapper.writeValueAsBytes(manifest));
            zip.putNextEntry(new ZipEntry(path));
            zip.write(data);
        }
        return new PackagePreviewRequest(storage.store(bytes.toByteArray(), "units.zip"));
    }
}
