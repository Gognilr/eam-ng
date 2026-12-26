package com.plant.eam.config.scenario;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.assertj.core.api.Assertions.tuple;

import com.plant.eam.common.api.BizException;
import com.plant.eam.common.security.UserPrincipal;
import com.plant.eam.config.api.DictionaryApi;
import com.plant.eam.config.api.DictionaryItemView;
import com.plant.eam.config.app.ConfigPackageService.PackageDiffEntry;
import com.plant.eam.config.app.ConfigPackageService.PreviewResult;
import com.plant.eam.config.spi.ConfigChangeType;
import com.plant.eam.config.spi.ConfigPackageStorage;
import com.plant.eam.config.web.ConfigPackageController;
import com.plant.eam.config.web.ConfigPackageController.PackageApplyRequest;
import com.plant.eam.config.web.ConfigPackageController.PackagePreviewRequest;
import com.plant.eam.config.web.DictionaryController;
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
@DisplayName("AC-CFG-001 新厂建档资产分类默认包（AC-ASSET-004 的 T07 前置）")
class AC_CFG_001_AssetCategoryDefaultsTest extends DemoScenarioSupport {
    private static final String TYPE = "ASSET_CATEGORY";
    private static final String ROOT = "db/seed/default/";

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
    @DisplayName("AC-CFG-001 预览不设默认分类，应用七个平级项后再次导入不改版本或同步序号")
    void applyAndRepeat() throws Exception {
        assertThat(references.item(TYPE, "MAIN")).isEmpty();
        var file = categoryPackage();
        var first = packages.preview(file);
        assertThat(first.counts()).containsExactly(Map.entry("dictionary", 7));
        assertThat(first.diff()).hasSize(7).allMatch(d -> d.changeType() == ConfigChangeType.NEW);
        assertThat(dictionaries.items(TYPE)).isEmpty();
        var selection = missingItems(first);
        packages.apply(first.id(), selection);
        var saved = dictionaries.items(TYPE);
        assertThat(saved)
                .allMatch(i -> !i.builtin() && i.enabled() && i.parentCode() == null)
                .extracting(i -> i.code(), i -> i.name())
                .containsExactly(
                        tuple("MAIN", "主要生产设备"),
                        tuple("AUX", "辅助生产设备"),
                        tuple("POWER", "动力设备"),
                        tuple("TRANSPORT", "运输设备"),
                        tuple("METER", "仪器仪表"),
                        tuple("IT", "信息设备"),
                        tuple("OTHER", "其他"));
        for (var item : saved) {
            assertThat(references.requireEnabledForReference(TYPE, item.code()).name())
                    .isEqualTo(item.name());
        }
        assertThat(references.item(TYPE, "UNKNOWN")).isEmpty();
        var again = packages.preview(file);
        assertThat(again.diff()).hasSize(7).allMatch(d -> d.changeType() == ConfigChangeType.SAME);
        packages.apply(again.id(), selection);
        assertThat(dictionaries.items(TYPE)).isEqualTo(saved);
        assertThatThrownBy(() -> packages.apply(again.id(), selection))
                .isInstanceOfSatisfying(
                        BizException.class, e -> assertThat(e.code()).isEqualTo("CFG-009"));
        assertThat(dictionaries.items(TYPE)).isEqualTo(saved);
    }

    @Test
    @DisplayName("AC-CFG-001 补缺保留企业同编码改名和停用项，只新增其余分类")
    void fillMissingOnly() throws Exception {
        var file = categoryPackage();
        var first = packages.preview(file);
        packages.apply(
                first.id(),
                new PackageApplyRequest(
                        Map.of(
                                "dictionary",
                                List.of("ASSET_CATEGORY/MAIN", "ASSET_CATEGORY/AUX"))));
        var main = dictionaries.items(TYPE).getFirst();
        dictionaries.update(
                TYPE,
                "MAIN",
                new UpdateDictionaryItemRequest(
                        "本厂主机", null, main.sort(), null, Map.of(), true, null, main.version()));
        dictionaries.disable(TYPE, "AUX");
        var preserved = dictionaries.items(TYPE);
        assertThat(preserved).hasSize(2);
        var preview = packages.preview(file);
        assertThat(preview.diff())
                .filteredOn(d -> d.changeType() == ConfigChangeType.MODIFIED)
                .extracting(PackageDiffEntry::code)
                .containsExactlyInAnyOrder("ASSET_CATEGORY/MAIN", "ASSET_CATEGORY/AUX");
        var missing = missingItems(preview);
        assertThat(missing.selectedItems().get("dictionary")).hasSize(5);
        packages.apply(preview.id(), missing);
        assertThat(dictionaries.items(TYPE)).hasSize(7).containsAll(preserved);
        assertThat(references.item(TYPE, "MAIN")).map(DictionaryItemView::name).contains("本厂主机");
        assertThat(references.item(TYPE, "AUX")).isEmpty();
        assertThat(references.item(TYPE, "POWER")).map(DictionaryItemView::name).contains("动力设备");
    }

    private static PackageApplyRequest missingItems(PreviewResult preview) {
        var codes =
                preview.diff().stream()
                        .filter(d -> d.changeType() == ConfigChangeType.NEW)
                        .map(PackageDiffEntry::code)
                        .toList();
        return new PackageApplyRequest(Map.of("dictionary", codes));
    }

    private PackagePreviewRequest categoryPackage() throws Exception {
        var resource = new ClassPathResource(ROOT + "config/dict/ASSET_CATEGORY.json");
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
        return new PackagePreviewRequest(storage.store(bytes.toByteArray(), "asset-category.zip"));
    }
}
