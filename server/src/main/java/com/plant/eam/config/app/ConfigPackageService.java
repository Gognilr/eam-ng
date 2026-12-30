package com.plant.eam.config.app;

import com.plant.eam.common.Ids;
import com.plant.eam.common.api.BizException;
import com.plant.eam.config.domain.ConfigErrors;
import com.plant.eam.config.spi.ConfigApplyMode;
import com.plant.eam.config.spi.ConfigChangeType;
import com.plant.eam.config.spi.ConfigContributor;
import com.plant.eam.config.spi.ConfigDiffEntry;
import com.plant.eam.config.spi.ConfigItem;
import com.plant.eam.config.spi.ConfigPackageInvalidException;
import com.plant.eam.config.spi.ConfigPackageStorage;
import com.plant.eam.config.spi.ExportScope;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Clock;
import java.time.OffsetDateTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.UUID;
import java.util.function.Supplier;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.zip.ZipEntry;
import java.util.zip.ZipInputStream;
import java.util.zip.ZipOutputStream;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.info.BuildProperties;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.core.type.TypeReference;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

@Service
public class ConfigPackageService {

    private static final int MAX_EXPANDED_BYTES = 20 * 1024 * 1024;
    private static final int BUFFER_SIZE = 8192;
    private static final Pattern VERSION = Pattern.compile("^(\\d+)\\.(\\d+)\\.(\\d+)(?:[-+].*)?$");
    private static final TypeReference<Map<String, Integer>> COUNTS_TYPE = new TypeReference<>() {};
    private static final TypeReference<Map<String, String>> CHECKSUMS_TYPE =
            new TypeReference<>() {};
    private static final TypeReference<List<ConfigItem>> ITEMS_TYPE = new TypeReference<>() {};

    private final JdbcTemplate jdbcTemplate;
    private final ObjectMapper objectMapper;
    private final ConfigPackageStorage packageStorage;
    private final List<ConfigContributor> contributors;
    private final Map<String, ConfigContributor> contributorsBySection;
    private final BuildProperties buildProperties;
    private final Clock clock;
    private final Ids ids;
    private final ConfigAuditWriter auditWriter;
    private final String environmentCode;

    public ConfigPackageService(
            JdbcTemplate jdbcTemplate,
            ObjectMapper objectMapper,
            ConfigPackageStorage packageStorage,
            List<ConfigContributor> contributors,
            BuildProperties buildProperties,
            Clock clock,
            Ids ids,
            ConfigAuditWriter auditWriter,
            @Value("${eam.environment-code:LOCAL}") String environmentCode) {
        this.jdbcTemplate = jdbcTemplate;
        this.objectMapper = objectMapper;
        this.packageStorage = packageStorage;
        this.contributors = List.copyOf(contributors);
        this.buildProperties = buildProperties;
        this.clock = clock;
        this.ids = ids;
        this.auditWriter = auditWriter;
        this.environmentCode = environmentCode;
        Map<String, ConfigContributor> indexed = new LinkedHashMap<>();
        for (ConfigContributor contributor : contributors) {
            if (contributor.section() == null
                    || !contributor.section().matches("[a-z][a-z0-9-]{0,31}")
                    || indexed.putIfAbsent(contributor.section(), contributor) != null) {
                throw new IllegalStateException("配置包部分编码无效或重复");
            }
        }
        this.contributorsBySection = Map.copyOf(indexed);
    }

    @Transactional
    public ExportResult export(Map<String, List<String>> selectedItems) {
        ConfigActor actor = ConfigActor.current();
        Map<String, List<ConfigItem>> packageItems = exportItems(selectedItems);
        Map<String, Integer> counts = new TreeMap<>();
        Map<String, byte[]> files = new TreeMap<>();
        Map<String, String> checksums = new TreeMap<>();
        for (Map.Entry<String, List<ConfigItem>> entry : packageItems.entrySet()) {
            if (entry.getValue().isEmpty()) {
                continue;
            }
            String filePath = filePath(entry.getKey());
            byte[] content = writeJson(entry.getValue());
            counts.put(entry.getKey(), entry.getValue().size());
            files.put(filePath, content);
            checksums.put(filePath, sha256(content));
        }
        OffsetDateTime exportedAt = OffsetDateTime.now(clock);
        PackageManifest manifest =
                new PackageManifest(
                        environmentCode, exportedAt.toString(), systemVersion(), counts, checksums);
        byte[] zip = zip(manifest, files);
        String packageName =
                "config-"
                        + exportedAt.format(DateTimeFormatter.ofPattern("yyyyMMddHHmmss"))
                        + ".zip";
        UUID fileId = packageStorage.store(zip, packageName);
        UUID logId = ids.newId();
        OffsetDateTime now = OffsetDateTime.now(clock);
        jdbcTemplate.update(
                "insert into sys.cfg_package_log (id, created_at, created_by, updated_at, updated_by, version, direction, package_name, source_env, system_version, file_id, summary, status) values (?, ?, ?, ?, ?, 0, 'EXPORT', ?, ?, ?, ?, ?::jsonb, 'EXPORTED')",
                logId,
                now,
                actor.id(),
                now,
                actor.id(),
                packageName,
                environmentCode,
                systemVersion(),
                fileId,
                writeJsonText(counts));
        auditWriter.write(
                "config.package.export",
                "CFG_PACKAGE",
                logId,
                "已导出配置包",
                Map.of("fileId", fileId, "counts", counts));
        return new ExportResult(fileId, packageName, counts);
    }

    private static final String SEED = "ASSET_SEED";

    private byte[] seed(String name) {
        try (var input =
                new org.springframework.core.io.ClassPathResource("db/seed/default/" + name)
                        .getInputStream()) {
            return input.readAllBytes();
        } catch (IOException error) {
            throw invalid("默认包缺少必要配置文件 " + name);
        }
    }

    private List<ConfigItem> entries(String path) {
        return objectMapper.readValue(seed(path), ITEMS_TYPE);
    }

    private ParsedPackage defaults() {
        var items = new TreeMap<String, List<ConfigItem>>();
        var dictionaries = new ArrayList<>(entries("config/dict/ASSET_CATEGORY.json"));
        dictionaries.addAll(entries("config/dict/UNIT.json"));
        dictionaries.addAll(entries("config/dict/SPECIALTY.json"));
        items.put("asset-domains", entries("asset/asset-domains.json"));
        items.put("dictionary", dictionaries);
        var requiredRules = Set.of("ASSET_EQUIP_CODE", "EQUIP_CHANGE");
        items.put(
                "number-rule",
                entries("config/number-rules.json").stream()
                        .filter(i -> requiredRules.contains(i.code()))
                        .toList());
        if (!items.get("number-rule").stream()
                        .map(item -> item.code())
                        .toList()
                        .containsAll(requiredRules)
                || items.get("number-rule").size() != requiredRules.size())
            throw invalid("缺少设备或变动编号规则");
        items.put("rule", entries("rule/ASSET_CHANGE_FLOW.json"));
        var approvals = new ArrayList<>(entries("approval/flows/ASSET_CHANGE_STD.json"));
        approvals.addAll(entries("approval/flows/ASSET_SCRAP.json"));
        items.put("approval", approvals);
        String version = requiredText(objectMapper.readTree(seed("manifest.json")), "seedVersion");
        var checksums = new TreeMap<String, String>();
        var counts = new TreeMap<String, Integer>();
        items.forEach(
                (section, rows) -> {
                    counts.put(section, rows.size());
                    checksums.put(filePath(section), sha256(writeJson(rows)));
                });
        return new ParsedPackage(
                new PackageManifest(
                        SEED, OffsetDateTime.now(clock).toString(), version, counts, checksums),
                items);
    }

    @Transactional
    public PreviewResult previewDefaults() {
        if (ConfigActor.current().id() == null) throw invalid("请使用本人账号登录");
        var defaults = defaults();
        var files = new TreeMap<String, byte[]>();
        defaults.items().forEach((section, rows) -> files.put(filePath(section), writeJson(rows)));
        return preview(packageStorage.store(zip(defaults.manifest(), files), "asset-seed.zip"));
    }

    @Transactional
    public PreviewResult preview(UUID fileId) {
        if (fileId == null) {
            throw invalid("缺少配置包文件编号");
        }
        ParsedPackage parsed = parse(packageStorage.read(fileId));
        Map<String, List<ConfigDiffEntry>> differences = diff(parsed.items());
        Map<String, Integer> counts = parsed.manifest().counts();
        String packageName = "来自 " + parsed.manifest().sourceEnv() + " 的配置包";
        UUID logId = ids.newId();
        ConfigActor actor = ConfigActor.current();
        OffsetDateTime now = OffsetDateTime.now(clock);
        jdbcTemplate.update(
                "insert into sys.cfg_package_log (id, created_at, created_by, updated_at, updated_by, version, direction, package_name, source_env, system_version, file_id, summary, diff, status) values (?, ?, ?, ?, ?, 0, 'IMPORT', ?, ?, ?, ?, ?::jsonb, ?::jsonb, 'PREVIEWED')",
                logId,
                now,
                actor.id(),
                now,
                actor.id(),
                packageName,
                parsed.manifest().sourceEnv(),
                parsed.manifest().systemVersion(),
                fileId,
                writeJsonText(counts),
                writeJsonText(differences));
        return new PreviewResult(
                logId,
                parsed.manifest().sourceEnv(),
                parsed.manifest().exportedAt(),
                parsed.manifest().systemVersion(),
                counts,
                flatten(differences));
    }

    @Transactional
    public void apply(UUID packageId, Map<String, List<String>> selectedItems) {
        if (packageId == null || selectedItems == null) {
            throw invalid("缺少配置包编号或选择的配置项");
        }
        Map<String, List<String>> selections = validatedSelections(selectedItems);
        ConfigActor actor = ConfigActor.current();
        PackageState state =
                jdbcTemplate
                        .query(
                                "select file_id from sys.cfg_package_log where id = ? and direction = 'IMPORT' and status = 'PREVIEWED' and created_by is not distinct from ? for update",
                                (rs, rowNum) ->
                                        new PackageState(rs.getObject("file_id", UUID.class)),
                                packageId,
                                actor.id())
                        .stream()
                        .findFirst()
                        .orElseThrow(
                                () ->
                                        new BizException(
                                                ConfigErrors.CONFIG_PACKAGE_STATE_INVALID,
                                                packageId));
        if (state.fileId() == null) {
            throw new BizException(ConfigErrors.CONFIG_PACKAGE_STATE_INVALID, "配置包文件已失效");
        }
        ParsedPackage parsed = parse(packageStorage.read(state.fileId()));
        boolean seed = SEED.equals(parsed.manifest().sourceEnv());
        if (seed) {
            if (actor.id() == null || selections.values().stream().allMatch(List::isEmpty))
                throw invalid("请选择本人预览中的新增项");
            var current = defaults().manifest();
            if (!current.systemVersion().equals(parsed.manifest().systemVersion())
                    || !current.checksums().equals(parsed.manifest().checksums()))
                throw invalid("默认配置版本已变，请重新预览");
            jdbcTemplate.execute(
                    "lock table sys.cfg_dict_item,sys.cfg_number_rule in share row exclusive mode");
        }
        Map<String, List<ConfigDiffEntry>> differences = diff(parsed.items());
        if (seed
                && !Boolean.TRUE.equals(
                        jdbcTemplate.queryForObject(
                                "select diff = ?::jsonb from sys.cfg_package_log where id=?",
                                Boolean.class,
                                writeJsonText(differences),
                                packageId))) throw invalid("预览后配置已变化，请重新核对差异");
        Map<String, List<ConfigItem>> bySection = parsed.items();
        Map<String, Map<String, ConfigItem>> itemsByCode = indexItems(bySection);
        Map<String, Map<String, ConfigChangeType>> changesByCode = indexChanges(differences);
        Map<String, List<String>> applied = new TreeMap<>();

        for (Map.Entry<String, List<String>> selection : selections.entrySet()) {
            String section = selection.getKey();
            ConfigContributor contributor = contributor(section);
            Set<String> selectedCodes = new LinkedHashSet<>(selection.getValue());
            List<ConfigItem> toApply = new ArrayList<>();
            for (String code : selectedCodes) {
                ConfigItem item = itemsByCode.getOrDefault(section, Map.of()).get(code);
                ConfigChangeType changeType =
                        changesByCode.getOrDefault(section, Map.of()).get(code);
                if (item == null || changeType == null) {
                    throw invalid("所选配置项不在预览结果中：" + code);
                }
                if (seed && changeType != ConfigChangeType.NEW)
                    throw invalid("初始化只能补新增项，请核对企业已有配置");
                if (changeType != ConfigChangeType.SAME) {
                    toApply.add(item);
                }
            }
            if (!toApply.isEmpty()) {
                var mode =
                        seed && Set.of("rule", "approval", "asset-domains").contains(section)
                                ? ConfigApplyMode.ADD_ONLY
                                : ConfigApplyMode.ADD_AND_UPDATE;
                invokeContributor(() -> contributor.apply(toApply, mode));
                applied.put(section, toApply.stream().map(ConfigItem::code).sorted().toList());
            }
        }

        OffsetDateTime now = OffsetDateTime.now(clock);
        int updated =
                jdbcTemplate.update(
                        "update sys.cfg_package_log set applied_items = ?::jsonb, status = 'APPLIED', updated_at = ?, updated_by = ?, version = version + 1 where id = ? and status = 'PREVIEWED' and created_by is not distinct from ?",
                        writeJsonText(applied),
                        now,
                        actor.id(),
                        packageId,
                        actor.id());
        if (updated != 1) {
            throw new BizException(ConfigErrors.CONFIG_PACKAGE_STATE_INVALID, packageId);
        }
        auditWriter.write(
                "config.package.apply",
                "CFG_PACKAGE",
                packageId,
                "已应用配置包所选配置项",
                Map.of("appliedItems", applied));
    }

    private Map<String, List<ConfigItem>> exportItems(Map<String, List<String>> selectedItems) {
        Map<String, List<String>> selections = validatedSelections(selectedItems);
        if (!selections.isEmpty()) {
            selections.keySet().forEach(this::contributor);
        }
        Map<String, List<ConfigItem>> result = new TreeMap<>();
        for (ConfigContributor contributor : contributors) {
            Set<String> codes =
                    new LinkedHashSet<>(selections.getOrDefault(contributor.section(), List.of()));
            List<ConfigItem> exported =
                    invokeContributor(() -> contributor.export(new ExportScope(codes)));
            if (!codes.isEmpty()) {
                Set<String> found =
                        exported.stream()
                                .map(ConfigItem::code)
                                .collect(java.util.stream.Collectors.toSet());
                if (!found.containsAll(codes)) {
                    throw invalid("部分配置项不存在：" + contributor.section());
                }
            }
            result.put(
                    contributor.section(),
                    exported.stream()
                            .sorted((left, right) -> left.code().compareTo(right.code()))
                            .toList());
        }
        return result;
    }

    private Map<String, List<String>> validatedSelections(Map<String, List<String>> selectedItems) {
        if (selectedItems == null || selectedItems.isEmpty()) {
            return Map.of();
        }
        Map<String, List<String>> selections = new TreeMap<>();
        for (Map.Entry<String, List<String>> entry : selectedItems.entrySet()) {
            String section = entry.getKey();
            List<String> codes = entry.getValue();
            if (section == null || codes == null) {
                throw invalid("配置项选择格式无效");
            }
            contributor(section);
            Set<String> distinctCodes = new LinkedHashSet<>();
            for (String code : codes) {
                if (code == null || code.isBlank() || !distinctCodes.add(code)) {
                    throw invalid("配置项选择格式无效");
                }
            }
            selections.put(section, List.copyOf(distinctCodes));
        }
        return Map.copyOf(selections);
    }

    private Map<String, List<ConfigDiffEntry>> diff(Map<String, List<ConfigItem>> items) {
        Map<String, List<ConfigDiffEntry>> differences = new TreeMap<>();
        for (Map.Entry<String, List<ConfigItem>> entry : items.entrySet()) {
            List<ConfigDiffEntry> sectionDiff =
                    invokeContributor(
                            () -> contributor(entry.getKey()).diff(entry.getValue()).entries());
            differences.put(entry.getKey(), sectionDiff);
        }
        return differences;
    }

    private ConfigContributor contributor(String section) {
        ConfigContributor contributor = contributorsBySection.get(section);
        if (contributor == null) {
            throw invalid("配置包包含尚未实现的部分：" + section);
        }
        return contributor;
    }

    private <T> T invokeContributor(Supplier<T> operation) {
        try {
            return operation.get();
        } catch (ConfigPackageInvalidException exception) {
            throw invalid(exception.getMessage());
        }
    }

    private void invokeContributor(Runnable operation) {
        try {
            operation.run();
        } catch (ConfigPackageInvalidException exception) {
            throw invalid(exception.getMessage());
        }
    }

    private ParsedPackage parse(byte[] zipBytes) {
        if (zipBytes == null || zipBytes.length == 0 || zipBytes.length > MAX_EXPANDED_BYTES) {
            throw invalid("配置包为空或超过 20 MB");
        }
        Map<String, byte[]> files = new TreeMap<>();
        int expandedBytes = 0;
        try (ZipInputStream zip = new ZipInputStream(new ByteArrayInputStream(zipBytes))) {
            ZipEntry entry;
            while ((entry = zip.getNextEntry()) != null) {
                if (entry.isDirectory() || !safeEntryName(entry.getName())) {
                    throw invalid("配置包路径无效：" + entry.getName());
                }
                ByteArrayOutputStream content = new ByteArrayOutputStream();
                byte[] buffer = new byte[BUFFER_SIZE];
                int read;
                while ((read = zip.read(buffer)) != -1) {
                    expandedBytes = Math.addExact(expandedBytes, read);
                    if (expandedBytes > MAX_EXPANDED_BYTES) {
                        throw invalid("配置包解压内容超过 20 MB");
                    }
                    content.write(buffer, 0, read);
                }
                if (files.putIfAbsent(entry.getName(), content.toByteArray()) != null) {
                    throw invalid("配置包包含重复路径：" + entry.getName());
                }
                zip.closeEntry();
            }
        } catch (BizException exception) {
            throw exception;
        } catch (Exception exception) {
            throw invalid("ZIP 结构无法读取");
        }

        byte[] manifestBytes = files.remove("manifest.json");
        if (manifestBytes == null) {
            throw invalid("缺少 manifest.json");
        }
        PackageManifest manifest = readManifest(manifestBytes);
        validateManifest(manifest, files);
        Map<String, List<ConfigItem>> items = new TreeMap<>();
        Map<String, Integer> actualCounts = new TreeMap<>();
        for (Map.Entry<String, byte[]> entry : files.entrySet()) {
            String section = entry.getKey().substring(0, entry.getKey().indexOf('/'));
            contributor(section);
            List<ConfigItem> parsedItems = readItems(entry.getValue());
            validateItems(section, parsedItems);
            items.computeIfAbsent(section, ignored -> new ArrayList<>()).addAll(parsedItems);
            actualCounts.merge(section, parsedItems.size(), Integer::sum);
        }
        if (!actualCounts.equals(new TreeMap<>(manifest.counts()))) {
            throw invalid("manifest 条目数与配置文件不一致");
        }
        for (Map.Entry<String, List<ConfigItem>> entry : items.entrySet()) {
            Set<String> seen = new LinkedHashSet<>();
            for (ConfigItem item : entry.getValue()) {
                if (!seen.add(item.code())) {
                    throw invalid("同一配置部分存在重复自然键：" + item.code());
                }
            }
            entry.setValue(List.copyOf(entry.getValue()));
        }
        validateCompatible(manifest.systemVersion());
        return new ParsedPackage(manifest, Map.copyOf(items));
    }

    private PackageManifest readManifest(byte[] content) {
        try {
            JsonNode json = objectMapper.readTree(content);
            String sourceEnv = requiredText(json, "sourceEnv");
            String exportedAt = requiredText(json, "exportedAt");
            String version = requiredText(json, "systemVersion");
            OffsetDateTime.parse(exportedAt);
            Map<String, Integer> counts =
                    objectMapper.readValue(json.path("counts").toString(), COUNTS_TYPE);
            Map<String, String> checksums =
                    objectMapper.readValue(json.path("checksums").toString(), CHECKSUMS_TYPE);
            // hardcode-ok: P3 sys.cfg_package_log.source_env varchar(50) storage limit.
            if (sourceEnv.length() > 50 || counts == null || checksums == null) {
                throw invalid("manifest 字段无效");
            }
            return new PackageManifest(sourceEnv, exportedAt, version, counts, checksums);
        } catch (BizException exception) {
            throw exception;
        } catch (Exception exception) {
            throw invalid("manifest.json 格式无效");
        }
    }

    private void validateManifest(PackageManifest manifest, Map<String, byte[]> files) {
        if (manifest.counts().values().stream().anyMatch(count -> count == null || count < 0)) {
            throw invalid("manifest 条目数无效");
        }
        if (!manifest.checksums().keySet().equals(files.keySet())) {
            throw invalid("manifest 校验文件列表与 ZIP 内容不一致");
        }
        for (Map.Entry<String, byte[]> entry : files.entrySet()) {
            String expected = manifest.checksums().get(entry.getKey());
            if (expected == null
                    || !expected.matches("[0-9a-fA-F]{64}")
                    || !expected.equalsIgnoreCase(sha256(entry.getValue()))) {
                throw invalid("配置文件 SHA-256 校验失败：" + entry.getKey());
            }
            String section = entry.getKey().substring(0, entry.getKey().indexOf('/'));
            if (!manifest.counts().containsKey(section)) {
                throw invalid("manifest 缺少部分条目数：" + section);
            }
        }
        for (String section : manifest.counts().keySet()) {
            contributor(section);
            if (files.keySet().stream().noneMatch(path -> path.startsWith(section + "/"))) {
                throw invalid("manifest 声明的配置部分没有文件：" + section);
            }
        }
    }

    private List<ConfigItem> readItems(byte[] content) {
        try {
            return objectMapper.readValue(content, ITEMS_TYPE);
        } catch (Exception exception) {
            throw invalid("配置部分必须是 ConfigItem 数组");
        }
    }

    private void validateItems(String section, List<ConfigItem> items) {
        if (items == null) {
            throw invalid("配置部分不能为空");
        }
        for (ConfigItem item : items) {
            if (item == null
                    || item.code() == null
                    || item.code().isBlank()
                    || item.content() == null) {
                throw invalid("配置项自然键或内容无效：" + section);
            }
        }
    }

    private static boolean safeEntryName(String name) {
        if (name == null
                || name.isBlank()
                || name.startsWith("/")
                || name.contains("\\")
                || name.contains(":")) {
            return false;
        }
        String[] parts = name.split("/", -1);
        if (parts.length == 1) {
            return "manifest.json".equals(name);
        }
        // hardcode-ok: P3 package file paths have exactly one section and one JSON filename.
        return parts.length == 2
                && parts[0].matches("[a-z][a-z0-9-]{0,31}")
                && parts[1].matches("[a-z0-9][a-z0-9._-]{0,63}\\.json")
                && !parts[1].contains("..")
                && !parts[1].contains("/");
    }

    private void validateCompatible(String sourceVersion) {
        String currentVersion = systemVersion();
        Matcher source = VERSION.matcher(sourceVersion);
        Matcher current = VERSION.matcher(currentVersion);
        if (!source.matches() || !current.matches() || !source.group(1).equals(current.group(1))) {
            throw new BizException(
                    ConfigErrors.CONFIG_PACKAGE_INCOMPATIBLE,
                    sourceVersion + " / " + currentVersion);
        }
    }

    private String systemVersion() {
        return buildProperties.getVersion();
    }

    private byte[] zip(PackageManifest manifest, Map<String, byte[]> files) {
        byte[] manifestContent = writeJson(manifest);
        long expandedSize = manifestContent.length;
        for (byte[] fileContent : files.values()) {
            expandedSize += fileContent.length;
            if (expandedSize > MAX_EXPANDED_BYTES) {
                throw invalid("配置包解压后超过 20 MB");
            }
        }
        try (ByteArrayOutputStream output = new ByteArrayOutputStream();
                ZipOutputStream zip = new ZipOutputStream(output)) {
            zip.putNextEntry(new ZipEntry("manifest.json"));
            zip.write(manifestContent);
            zip.closeEntry();
            for (Map.Entry<String, byte[]> entry : files.entrySet()) {
                zip.putNextEntry(new ZipEntry(entry.getKey()));
                zip.write(entry.getValue());
                zip.closeEntry();
            }
            zip.finish();
            if (output.size() > MAX_EXPANDED_BYTES) {
                throw invalid("导出配置包超过 20 MB");
            }
            return output.toByteArray();
        } catch (BizException exception) {
            throw exception;
        } catch (IOException exception) {
            throw new IllegalStateException("生成配置包失败", exception);
        }
    }

    private byte[] writeJson(Object value) {
        try {
            return objectMapper.writeValueAsBytes(value);
        } catch (Exception exception) {
            throw invalid("配置包 JSON 无法序列化");
        }
    }

    private String writeJsonText(Object value) {
        try {
            return objectMapper.writeValueAsString(value);
        } catch (Exception exception) {
            throw invalid("配置包 JSON 无法序列化");
        }
    }

    private static String sha256(byte[] content) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(content));
        } catch (NoSuchAlgorithmException exception) {
            throw new IllegalStateException("JDK 不支持 SHA-256", exception);
        }
    }

    private static String requiredText(JsonNode json, String property) {
        JsonNode value = json.path(property);
        if (!value.isTextual() || value.asString().isBlank()) {
            throw invalid("manifest 缺少 " + property);
        }
        return value.asString();
    }

    private static String filePath(String section) {
        String fileName =
                switch (section) {
                    case "dictionary" -> "dicts.json";
                    case "number-rule" -> "number-rules.json";
                    case "system-param" -> "params.json";
                    case "feature-flag" -> "feature-flags.json";
                    case "form" -> "forms.json";
                    case "rule" -> "rules.json";
                    default -> section + ".json";
                };
        return section + "/" + fileName;
    }

    private static Map<String, Map<String, ConfigItem>> indexItems(
            Map<String, List<ConfigItem>> items) {
        Map<String, Map<String, ConfigItem>> result = new TreeMap<>();
        items.forEach(
                (section, sectionItems) -> {
                    Map<String, ConfigItem> byCode = new TreeMap<>();
                    sectionItems.forEach(item -> byCode.put(item.code(), item));
                    result.put(section, byCode);
                });
        return result;
    }

    private static Map<String, Map<String, ConfigChangeType>> indexChanges(
            Map<String, List<ConfigDiffEntry>> differences) {
        Map<String, Map<String, ConfigChangeType>> result = new TreeMap<>();
        differences.forEach(
                (section, entries) -> {
                    Map<String, ConfigChangeType> byCode = new TreeMap<>();
                    entries.forEach(entry -> byCode.put(entry.code(), entry.changeType()));
                    result.put(section, byCode);
                });
        return result;
    }

    private static List<PackageDiffEntry> flatten(Map<String, List<ConfigDiffEntry>> differences) {
        List<PackageDiffEntry> result = new ArrayList<>();
        differences.forEach(
                (section, entries) ->
                        entries.forEach(
                                entry ->
                                        result.add(
                                                new PackageDiffEntry(
                                                        section,
                                                        entry.code(),
                                                        entry.name(),
                                                        entry.changeType()))));
        return List.copyOf(result);
    }

    private static BizException invalid(String detail) {
        return new BizException(ConfigErrors.CONFIG_PACKAGE_INVALID, detail);
    }

    public record ExportResult(UUID fileId, String packageName, Map<String, Integer> counts) {
        public ExportResult {
            counts = Map.copyOf(counts);
        }
    }

    public record PreviewResult(
            UUID id,
            String sourceEnv,
            String exportedAt,
            String systemVersion,
            Map<String, Integer> counts,
            List<PackageDiffEntry> diff) {
        public PreviewResult {
            counts = Map.copyOf(counts);
            diff = List.copyOf(diff);
        }
    }

    public record PackageDiffEntry(
            String section, String code, String name, ConfigChangeType changeType) {}

    private record PackageManifest(
            String sourceEnv,
            String exportedAt,
            String systemVersion,
            Map<String, Integer> counts,
            Map<String, String> checksums) {
        private PackageManifest {
            counts = Map.copyOf(counts);
            checksums = Map.copyOf(checksums);
        }
    }

    private record ParsedPackage(PackageManifest manifest, Map<String, List<ConfigItem>> items) {}

    private record PackageState(UUID fileId) {}
}
