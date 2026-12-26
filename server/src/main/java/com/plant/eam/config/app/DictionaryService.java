package com.plant.eam.config.app;

import com.plant.eam.common.Ids;
import com.plant.eam.common.api.BizException;
import com.plant.eam.config.api.DictionaryApi;
import com.plant.eam.config.api.DictionaryItemView;
import com.plant.eam.config.api.DictionaryTypeView;
import com.plant.eam.config.domain.ConfigErrors;
import java.security.MessageDigest;
import java.time.Clock;
import java.time.OffsetDateTime;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import org.springframework.core.io.ClassPathResource;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.springframework.util.function.SingletonSupplier;
import tools.jackson.core.type.TypeReference;
import tools.jackson.databind.ObjectMapper;

@Service
public class DictionaryService implements DictionaryApi {

    private static final TypeReference<Map<String, Object>> EXTRA_TYPE = new TypeReference<>() {};

    private final JdbcTemplate jdbcTemplate;
    private final ObjectMapper objectMapper;
    private final Ids ids;
    private final Clock clock;
    private final ConfigAuditWriter auditWriter;
    private final RowMapper<DictionaryItemView> dictionaryItemViewMapper;
    private final RowMapper<DictionaryItemRecord> dictionaryItemRecordMapper;
    private final SingletonSupplier<Set<String>> defaultUnitKeys =
            SingletonSupplier.of(this::loadDefaultUnitKeys);
    private volatile List<DictionaryTypeView> cache;

    public DictionaryService(
            JdbcTemplate jdbcTemplate,
            ObjectMapper objectMapper,
            Ids ids,
            Clock clock,
            ConfigAuditWriter auditWriter) {
        this.jdbcTemplate = jdbcTemplate;
        this.objectMapper = objectMapper;
        this.ids = ids;
        this.clock = clock;
        this.auditWriter = auditWriter;
        this.dictionaryItemViewMapper =
                (rs, rowNum) ->
                        new DictionaryItemView(
                                rs.getString("code"),
                                rs.getString("name"),
                                rs.getString("parent_code"),
                                rs.getInt("sort"),
                                rs.getString("color"),
                                readExtra(rs.getString("extra")),
                                rs.getBoolean("builtin"),
                                rs.getBoolean("enabled"),
                                rs.getString("remark"),
                                rs.getLong("sync_seq"));
        this.dictionaryItemRecordMapper =
                (rs, rowNum) ->
                        new DictionaryItemRecord(
                                rs.getString("code"),
                                rs.getString("name"),
                                rs.getString("parent_code"),
                                rs.getInt("sort"),
                                rs.getString("color"),
                                readExtra(rs.getString("extra")),
                                rs.getBoolean("builtin"),
                                rs.getBoolean("enabled"),
                                rs.getString("remark"),
                                rs.getLong("sync_seq"),
                                rs.getLong("version"));
    }

    @Override
    public List<DictionaryTypeView> all() {
        // 事务内读自己的快照，但绝不把未提交或较旧的事务快照放入共享缓存。
        if (TransactionSynchronizationManager.isActualTransactionActive()) {
            return loadDictionaries();
        }
        List<DictionaryTypeView> current = cache;
        if (current != null) {
            return current;
        }
        synchronized (this) {
            if (cache == null) {
                cache = loadDictionaries();
            }
            return cache;
        }
    }

    private List<DictionaryTypeView> loadDictionaries() {
        // 单条查询保证类型与字典项来自同一数据库快照，并保留无启用项的字典类型与原排序。
        return jdbcTemplate.query(
                """
                select t.code as type_code, t.name as type_name, t.module_code, t.hierarchical,
                       t.items_editable, i.code, i.name, i.parent_code, i.sort, i.color,
                       i.extra::text, i.builtin, i.enabled, i.remark, i.sync_seq
                from sys.cfg_dict_type t
                left join sys.cfg_dict_item i on i.type_code = t.code and i.enabled = true
                order by t.code, i.sort, i.code
                """,
                rs -> {
                    Map<String, DictionarySnapshot> types = new LinkedHashMap<>();
                    int row = 0;
                    while (rs.next()) {
                        String typeCode = rs.getString("type_code");
                        DictionarySnapshot type = types.get(typeCode);
                        if (type == null) {
                            type =
                                    new DictionarySnapshot(
                                            typeCode,
                                            rs.getString("type_name"),
                                            rs.getString("module_code"),
                                            rs.getBoolean("hierarchical"),
                                            rs.getBoolean("items_editable"),
                                            new ArrayList<>());
                            types.put(typeCode, type);
                        }
                        if (rs.getString("code") != null) {
                            type.items().add(dictionaryItemViewMapper.mapRow(rs, row));
                        }
                        row++;
                    }
                    return types.values().stream().map(DictionarySnapshot::view).toList();
                });
    }

    private record DictionarySnapshot(
            String code,
            String name,
            String moduleCode,
            boolean hierarchical,
            boolean itemsEditable,
            List<DictionaryItemView> items) {
        DictionaryTypeView view() {
            return new DictionaryTypeView(
                    code, name, moduleCode, hierarchical, itemsEditable, items);
        }
    }

    public String etag(List<DictionaryTypeView> dictionaries) {
        try {
            byte[] bytes = objectMapper.writeValueAsBytes(dictionaries);
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes));
        } catch (Exception exception) {
            throw new BizException(ConfigErrors.CONFIGURATION_INVALID, "字典 ETag 生成失败");
        }
    }

    @Override
    @Transactional(readOnly = true)
    public Optional<DictionaryItemView> item(String typeCode, String itemCode) {
        return jdbcTemplate
                .query(
                        "select code, name, parent_code, sort, color, extra::text, builtin, enabled, remark, sync_seq from sys.cfg_dict_item where type_code = ? and code = ? and enabled = true",
                        dictionaryItemViewMapper,
                        typeCode,
                        itemCode)
                .stream()
                .findFirst();
    }

    @Transactional(readOnly = true)
    public List<DictionaryItemRecord> items(String typeCode) {
        requireType(typeCode);
        return jdbcTemplate.query(
                "select code, name, parent_code, sort, color, extra::text, builtin, enabled, remark, sync_seq, version from sys.cfg_dict_item where type_code = ? order by sort, code",
                dictionaryItemRecordMapper,
                typeCode);
    }

    @Override
    @Transactional(propagation = org.springframework.transaction.annotation.Propagation.MANDATORY)
    public DictionaryItemView requireEnabledForReference(String typeCode, String itemCode) {
        if (!org.springframework.transaction.support.TransactionSynchronizationManager
                .isActualTransactionActive())
            throw new BizException(com.plant.eam.common.CommonErrors.ACCESS_DENIED);
        var rows =
                jdbcTemplate.query(
                        "select * from sys.cfg_dict_item where type_code=? and code=? for share",
                        dictionaryItemViewMapper,
                        typeCode,
                        itemCode);
        if (rows.isEmpty() || !rows.getFirst().enabled())
            throw new BizException(ConfigErrors.CONFIGURATION_INVALID, "字典引用缺失或停用");
        return rows.getFirst();
    }

    @Transactional
    public DictionaryItemRecord create(String typeCode, CreateDictionaryItemCommand request) {
        return create(typeCode, request, false);
    }

    @Transactional
    void createFromPackage(String typeCode, CreateDictionaryItemCommand request) {
        create(typeCode, request, true);
    }

    private DictionaryItemRecord create(
            String typeCode, CreateDictionaryItemCommand request, boolean fromPackage) {
        TypeInfo type = requireType(typeCode);
        if (!type.itemsEditable()) {
            throw new BizException(ConfigErrors.BUILTIN_CONFIGURATION_IMMUTABLE, typeCode);
        }
        if (!fromPackage || !isDefaultUnitKey(typeCode + "/" + request.code())) {
            requireCode(request.code());
        }
        requireName(request.name());
        validateParent(type, request.parentCode());
        if (exists(typeCode, request.code())) {
            throw new BizException(ConfigErrors.CONFIGURATION_CONFLICT, request.code());
        }
        ConfigActor actor = ConfigActor.current();
        OffsetDateTime now = OffsetDateTime.now(clock);
        jdbcTemplate.update(
                "insert into sys.cfg_dict_item (id, created_at, created_by, updated_at, updated_by, version, type_code, code, name, parent_code, sort, color, extra, builtin, enabled, remark) values (?, ?, ?, ?, ?, 0, ?, ?, ?, ?, ?, ?, ?::jsonb, false, true, ?)",
                ids.newId(),
                now,
                actor.id(),
                now,
                actor.id(),
                typeCode,
                request.code(),
                request.name(),
                request.parentCode(),
                request.sort() == null ? 0 : request.sort(),
                request.color(),
                json(request.extra()),
                request.remark());
        invalidateAfterCommit();
        auditWriter.write(
                "config.dictionary.create",
                "CFG_DICT_ITEM",
                null,
                "已新增字典项",
                Map.of("typeCode", typeCode, "itemCode", request.code()));
        return findItem(typeCode, request.code());
    }

    @Transactional
    public DictionaryItemRecord update(
            String typeCode, String itemCode, UpdateDictionaryItemCommand request) {
        TypeInfo type = requireType(typeCode);
        ItemState old = findState(typeCode, itemCode);
        requireName(request.name());
        if (request.version() == null) {
            throw new BizException(ConfigErrors.CONFIGURATION_INVALID, "缺少字典项版本号");
        }
        validateParent(type, request.parentCode());
        if (old.builtin()
                && (different(request.parentCode(), old.parentCode())
                        || different(request.sort(), old.sort())
                        || different(request.color(), old.color())
                        || (request.extra() != null && !request.extra().equals(old.extra()))
                        || different(request.enabled(), old.enabled())
                        || different(request.remark(), old.remark()))) {
            throw new BizException(ConfigErrors.BUILTIN_CONFIGURATION_IMMUTABLE, itemCode);
        }
        if (request.enabled() != null && !request.enabled() && old.builtin()) {
            throw new BizException(ConfigErrors.BUILTIN_CONFIGURATION_IMMUTABLE, itemCode);
        }
        ConfigActor actor = ConfigActor.current();
        int updated =
                jdbcTemplate.update(
                        "update sys.cfg_dict_item set name = ?, parent_code = ?, sort = ?, color = ?, extra = ?::jsonb, enabled = ?, remark = ?, updated_at = ?, updated_by = ?, version = version + 1 where type_code = ? and code = ? and version = ?",
                        request.name(),
                        request.parentCode(),
                        request.sort() == null ? old.sort() : request.sort(),
                        request.color(),
                        json(request.extra()),
                        request.enabled() == null ? old.enabled() : request.enabled(),
                        request.remark(),
                        OffsetDateTime.now(clock),
                        actor.id(),
                        typeCode,
                        itemCode,
                        request.version());
        if (updated != 1) {
            throw new BizException(ConfigErrors.CONFIGURATION_CONFLICT, itemCode);
        }
        invalidateAfterCommit();
        auditWriter.write(
                "config.dictionary.update",
                "CFG_DICT_ITEM",
                null,
                "已修改字典项",
                Map.of("typeCode", typeCode, "itemCode", itemCode));
        return findItem(typeCode, itemCode);
    }

    @Transactional
    public void disable(String typeCode, String itemCode) {
        TypeInfo type = requireType(typeCode);
        ItemState old = findState(typeCode, itemCode);
        if (old.builtin() || !type.itemsEditable()) {
            throw new BizException(ConfigErrors.BUILTIN_CONFIGURATION_IMMUTABLE, itemCode);
        }
        ConfigActor actor = ConfigActor.current();
        int updated =
                jdbcTemplate.update(
                        "update sys.cfg_dict_item set enabled = false, updated_at = ?, updated_by = ?, version = version + 1 where type_code = ? and code = ? and enabled = true",
                        OffsetDateTime.now(clock),
                        actor.id(),
                        typeCode,
                        itemCode);
        if (updated == 0) {
            throw new BizException(ConfigErrors.CONFIGURATION_CONFLICT, itemCode);
        }
        invalidateAfterCommit();
        auditWriter.write(
                "config.dictionary.disable",
                "CFG_DICT_ITEM",
                null,
                "已停用字典项",
                Map.of("typeCode", typeCode, "itemCode", itemCode));
    }

    private TypeInfo requireType(String typeCode) {
        return jdbcTemplate
                .query(
                        "select code, hierarchical, items_editable from sys.cfg_dict_type where code = ?",
                        (rs, rowNum) ->
                                new TypeInfo(
                                        rs.getString("code"),
                                        rs.getBoolean("hierarchical"),
                                        rs.getBoolean("items_editable")),
                        typeCode)
                .stream()
                .findFirst()
                .orElseThrow(
                        () -> new BizException(ConfigErrors.CONFIGURATION_NOT_FOUND, typeCode));
    }

    private ItemState findState(String typeCode, String itemCode) {
        return jdbcTemplate
                .query(
                        "select code, name, parent_code, sort, color, extra::text, builtin, enabled, remark, version from sys.cfg_dict_item where type_code = ? and code = ?",
                        (rs, rowNum) ->
                                new ItemState(
                                        rs.getString("code"),
                                        rs.getString("name"),
                                        rs.getString("parent_code"),
                                        rs.getInt("sort"),
                                        rs.getString("color"),
                                        readExtra(rs.getString("extra")),
                                        rs.getBoolean("builtin"),
                                        rs.getBoolean("enabled"),
                                        rs.getString("remark"),
                                        rs.getLong("version")),
                        typeCode,
                        itemCode)
                .stream()
                .findFirst()
                .orElseThrow(
                        () ->
                                new BizException(
                                        ConfigErrors.CONFIGURATION_NOT_FOUND,
                                        typeCode + "/" + itemCode));
    }

    private DictionaryItemRecord findItem(String typeCode, String itemCode) {
        return jdbcTemplate.queryForObject(
                "select code, name, parent_code, sort, color, extra::text, builtin, enabled, remark, sync_seq, version from sys.cfg_dict_item where type_code = ? and code = ?",
                dictionaryItemRecordMapper,
                typeCode,
                itemCode);
    }

    private boolean exists(String typeCode, String itemCode) {
        Integer count =
                jdbcTemplate.queryForObject(
                        "select count(*) from sys.cfg_dict_item where type_code = ? and code = ?",
                        Integer.class,
                        typeCode,
                        itemCode);
        return count != null && count > 0;
    }

    private void validateParent(TypeInfo type, String parentCode) {
        if (parentCode == null) {
            return;
        }
        if (!type.hierarchical()) {
            throw new BizException(ConfigErrors.CONFIGURATION_INVALID, "非层级字典不能指定上级");
        }
        if (!exists(type.code(), parentCode)) {
            throw new BizException(ConfigErrors.CONFIGURATION_NOT_FOUND, parentCode);
        }
    }

    boolean isDefaultUnitKey(String key) {
        return key.startsWith("UNIT/") && defaultUnitKeys.obtain().contains(key);
    }

    // 09 §7：只从本机默认目录读原符号，上传包不能自行声明编码例外。
    private Set<String> loadDefaultUnitKeys() {
        var resource = new ClassPathResource("db/seed/default/config/dict/UNIT.json");
        try (var input = resource.getInputStream()) {
            var keys = new HashSet<String>();
            for (var item : objectMapper.readTree(input)) {
                keys.add(item.required("code").asString());
            }
            return Set.copyOf(keys);
        } catch (Exception exception) {
            throw new BizException(ConfigErrors.CONFIGURATION_INVALID, "默认计量单位目录读取失败");
        }
    }

    private static void requireCode(String code) {
        if (code == null || !code.matches("[A-Z][A-Z0-9_]{0,63}")) {
            throw new BizException(ConfigErrors.CONFIGURATION_INVALID, "字典项编码格式无效");
        }
    }

    private static void requireName(String name) {
        // hardcode-ok: P3 sys.cfg_dict_item.name varchar(100) storage limit.
        if (name == null || name.isBlank() || name.length() > 100) {
            throw new BizException(ConfigErrors.CONFIGURATION_INVALID, "字典项名称不能为空且不能超过 100 个字符");
        }
    }

    private void invalidateAfterCommit() {
        TransactionSynchronizationManager.registerSynchronization(
                new TransactionSynchronization() {
                    @Override
                    public void afterCompletion(int status) {
                        if (status == STATUS_COMMITTED) {
                            // 与冷加载使用同一把锁，避免旧快照在提交后的失效之后回填。
                            synchronized (DictionaryService.this) {
                                cache = null;
                            }
                        }
                    }
                });
    }

    private String json(Map<String, Object> value) {
        if (value == null) {
            return null;
        }
        try {
            return objectMapper.writeValueAsString(value);
        } catch (Exception exception) {
            throw new BizException(ConfigErrors.CONFIGURATION_INVALID, "字典项附加属性无效");
        }
    }

    private Map<String, Object> readExtra(String value) {
        if (value == null) {
            return Map.of();
        }
        try {
            return objectMapper.readValue(value, EXTRA_TYPE);
        } catch (Exception exception) {
            throw new BizException(ConfigErrors.CONFIGURATION_INVALID, "字典项附加属性无效");
        }
    }

    private static boolean different(Object incoming, Object current) {
        return incoming != null && !incoming.equals(current);
    }

    public record CreateDictionaryItemCommand(
            String code,
            String name,
            String parentCode,
            Integer sort,
            String color,
            Map<String, Object> extra,
            String remark) {}

    public record UpdateDictionaryItemCommand(
            String name,
            String parentCode,
            Integer sort,
            String color,
            Map<String, Object> extra,
            Boolean enabled,
            String remark,
            Long version) {}

    public record DictionaryItemRecord(
            String code,
            String name,
            String parentCode,
            int sort,
            String color,
            Map<String, Object> extra,
            boolean builtin,
            boolean enabled,
            String remark,
            long syncSeq,
            long version) {}

    private record TypeInfo(String code, boolean hierarchical, boolean itemsEditable) {}

    private record ItemState(
            String code,
            String name,
            String parentCode,
            int sort,
            String color,
            Map<String, Object> extra,
            boolean builtin,
            boolean enabled,
            String remark,
            long version) {}
}
