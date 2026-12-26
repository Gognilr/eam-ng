package com.plant.eam.config.app;

import com.plant.eam.common.api.BizException;
import com.plant.eam.config.domain.ConfigErrors;
import com.plant.eam.config.spi.ConfigApplyMode;
import com.plant.eam.config.spi.ConfigItem;
import com.plant.eam.config.spi.ExportScope;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import org.springframework.stereotype.Component;
import tools.jackson.databind.ObjectMapper;

@Component
class DictionaryConfigContributor extends AbstractConfigContributor {

    private final DictionaryService dictionaryService;

    DictionaryConfigContributor(ObjectMapper objectMapper, DictionaryService dictionaryService) {
        super(objectMapper);
        this.dictionaryService = dictionaryService;
    }

    @Override
    public String section() {
        return "dictionary";
    }

    @Override
    public List<ConfigItem> export(ExportScope scope) {
        List<ConfigItem> result = new ArrayList<>();
        for (var type : dictionaryService.all()) {
            for (DictionaryService.DictionaryItemRecord value :
                    dictionaryService.items(type.code())) {
                String naturalKey = type.code() + "/" + value.code();
                if (!scope.includes(naturalKey)) {
                    continue;
                }
                result.add(item(naturalKey, value.name(), content(type.code(), value)));
            }
        }
        return List.copyOf(result);
    }

    @Override
    public com.plant.eam.config.spi.ConfigDiffResult diff(List<ConfigItem> incoming) {
        Map<String, ConfigItem> current = new LinkedHashMap<>();
        for (ConfigItem item : export(new ExportScope(java.util.Set.of()))) {
            current.put(item.code(), item);
        }
        return compare(incoming, current::get);
    }

    @Override
    public void apply(List<ConfigItem> items, ConfigApplyMode mode) {
        if (mode != ConfigApplyMode.ADD_AND_UPDATE) {
            throw invalid("不支持的字典配置应用模式");
        }
        List<DictionaryValue> values = items.stream().map(this::decode).toList();
        for (DictionaryValue value : values) {
            applyWithoutParent(value);
        }
        for (DictionaryValue value : values) {
            if (value.parentCode() != null) {
                DictionaryService.DictionaryItemRecord existing =
                        existing(value.typeCode(), value.code());
                if (existing != null && !existing.builtin()) {
                    dictionaryService.update(
                            value.typeCode(),
                            value.code(),
                            new DictionaryService.UpdateDictionaryItemCommand(
                                    value.name(),
                                    value.parentCode(),
                                    value.sort(),
                                    value.color(),
                                    value.extra(),
                                    value.enabled(),
                                    value.remark(),
                                    existing.version()));
                }
            }
        }
    }

    private void applyWithoutParent(DictionaryValue value) {
        DictionaryService.DictionaryItemRecord old = existing(value.typeCode(), value.code());
        boolean declaredBuiltin = Boolean.TRUE.equals(value.builtin());
        if (old != null && old.builtin()) {
            if (!declaredBuiltin
                    || !Objects.equals(old.parentCode(), value.parentCode())
                    || old.sort() != value.sort()
                    || !Objects.equals(old.color(), value.color())
                    || !Objects.equals(old.extra(), value.extra())
                    || old.enabled() != value.enabled()
                    || !Objects.equals(old.remark(), value.remark())) {
                throw new BizException(ConfigErrors.BUILTIN_CONFIGURATION_IMMUTABLE, value.code());
            }
            dictionaryService.update(
                    value.typeCode(),
                    value.code(),
                    new DictionaryService.UpdateDictionaryItemCommand(
                            value.name(),
                            old.parentCode(),
                            old.sort(),
                            old.color(),
                            old.extra(),
                            old.enabled(),
                            old.remark(),
                            old.version()));
            return;
        }
        if (declaredBuiltin) {
            throw new BizException(ConfigErrors.BUILTIN_CONFIGURATION_IMMUTABLE, value.code());
        }
        if (old == null) {
            dictionaryService.createFromPackage(
                    value.typeCode(),
                    new DictionaryService.CreateDictionaryItemCommand(
                            value.code(),
                            value.name(),
                            null,
                            value.sort(),
                            value.color(),
                            value.extra(),
                            value.remark()));
            old = existing(value.typeCode(), value.code());
            if (old == null) {
                throw invalid("字典项新增后未找到：" + value.code());
            }
            if (!value.enabled()) {
                dictionaryService.update(
                        value.typeCode(),
                        value.code(),
                        new DictionaryService.UpdateDictionaryItemCommand(
                                value.name(),
                                null,
                                value.sort(),
                                value.color(),
                                value.extra(),
                                false,
                                value.remark(),
                                old.version()));
            }
            return;
        }
        dictionaryService.update(
                value.typeCode(),
                value.code(),
                new DictionaryService.UpdateDictionaryItemCommand(
                        value.name(),
                        null,
                        value.sort(),
                        value.color(),
                        value.extra(),
                        value.enabled(),
                        value.remark(),
                        old.version()));
    }

    private DictionaryValue decode(ConfigItem item) {
        // 09 §7：仅随系统提供的 UNIT 符号可包含斜杠，后半段须原样参与内容核对。
        int limit = dictionaryService.isDefaultUnitKey(item.code()) ? 2 : -1;
        String[] parts = item.code().split("/", limit);
        // hardcode-ok: P3 dictionary natural keys use the fixed TYPE/ITEM shape.
        if (parts.length != 2 || parts[0].isBlank() || parts[1].isBlank()) {
            throw invalid("字典自然键必须为 字典类型/字典项编码");
        }
        try {
            DictionaryContent content =
                    objectMapper.readValue(
                            objectMapper.writeValueAsBytes(item.content()),
                            DictionaryContent.class);
            if (content.typeCode() != null && !content.typeCode().equals(parts[0])) {
                throw invalid("字典类型与自然键不一致");
            }
            if (content.code() != null && !content.code().equals(parts[1])) {
                throw invalid("字典项编码与自然键不一致");
            }
            if (item.name() == null || item.name().isBlank()) {
                throw invalid("字典项名称不能为空");
            }
            return new DictionaryValue(
                    parts[0],
                    parts[1],
                    item.name(),
                    content.parentCode(),
                    content.sort() == null ? 0 : content.sort(),
                    content.color(),
                    content.extra(),
                    content.builtin(),
                    content.enabled() == null || content.enabled(),
                    content.remark());
        } catch (BizException exception) {
            throw exception;
        } catch (Exception exception) {
            throw invalid("字典配置内容格式无效");
        }
    }

    private DictionaryService.DictionaryItemRecord existing(String typeCode, String itemCode) {
        return dictionaryService.items(typeCode).stream()
                .filter(value -> value.code().equals(itemCode))
                .findFirst()
                .orElse(null);
    }

    private static Map<String, Object> content(
            String typeCode, DictionaryService.DictionaryItemRecord value) {
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("typeCode", typeCode);
        result.put("code", value.code());
        result.put("name", value.name());
        result.put("parentCode", value.parentCode());
        result.put("sort", value.sort());
        result.put("color", value.color());
        result.put("extra", value.extra());
        result.put("builtin", value.builtin());
        result.put("enabled", value.enabled());
        result.put("remark", value.remark());
        return result;
    }

    private static BizException invalid(String detail) {
        return new BizException(ConfigErrors.CONFIG_PACKAGE_INVALID, detail);
    }

    private record DictionaryContent(
            String typeCode,
            String code,
            String parentCode,
            Integer sort,
            String color,
            Map<String, Object> extra,
            Boolean builtin,
            Boolean enabled,
            String remark) {}

    private record DictionaryValue(
            String typeCode,
            String code,
            String name,
            String parentCode,
            int sort,
            String color,
            Map<String, Object> extra,
            Boolean builtin,
            boolean enabled,
            String remark) {}
}
