package com.plant.eam.audit.app;

import com.plant.eam.audit.api.*;
import com.plant.eam.audit.spi.SignatureIdentityPort;
import com.plant.eam.common.Ids;
import com.plant.eam.config.spi.*;
import java.time.*;
import java.util.*;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.databind.ObjectMapper;

/** 策略通过配置包管理，保留现场配置，不物理删除策略。 */
@Component
class SignaturePolicyContributor implements ConfigContributor {
    private final JdbcTemplate jdbc;
    private final Ids ids;
    private final Clock clock;
    private final ObjectMapper json;
    private final AuditApi audit;
    private final SignatureIdentityPort identity;

    SignaturePolicyContributor(
            JdbcTemplate jdbc,
            Ids ids,
            Clock clock,
            ObjectMapper json,
            AuditApi audit,
            SignatureIdentityPort identity) {
        this.jdbc = jdbc;
        this.ids = ids;
        this.clock = clock;
        this.json = json;
        this.audit = audit;
        this.identity = identity;
    }

    public String section() {
        return "audit";
    }

    @Transactional(readOnly = true)
    public List<ConfigItem> export(ExportScope scope) {
        return jdbc
                .query(
                        "select purpose,doc_type,level,allow_sample,statement,remark from sys.aud_signature_policy order by purpose,doc_type nulls first",
                        (rs, n) -> {
                            String purpose = rs.getString(1), type = rs.getString(2);
                            Map<String, Object> c = new LinkedHashMap<>();
                            c.put("purpose", purpose);
                            c.put("docType", type);
                            c.put("level", rs.getString(3));
                            c.put("allowSample", rs.getBoolean(4));
                            c.put("statement", rs.getString(5));
                            c.put("remark", rs.getString(6));
                            return new ConfigItem(key(purpose, type), purpose, c, null);
                        })
                .stream()
                .filter(i -> scope.includes(i.code()))
                .toList();
    }

    @Transactional(readOnly = true)
    public ConfigDiffResult diff(List<ConfigItem> incoming) {
        Map<String, ConfigItem> current = new HashMap<>();
        export(new ExportScope(Set.of())).forEach(i -> current.put(i.code(), i));
        return new ConfigDiffResult(
                section(),
                incoming.stream()
                        .map(
                                i -> {
                                    validate(i);
                                    var old = current.get(i.code());
                                    return new ConfigDiffEntry(
                                            i.code(),
                                            i.name(),
                                            old == null
                                                    ? ConfigChangeType.NEW
                                                    : json.valueToTree(old.content())
                                                                    .equals(
                                                                            json.valueToTree(
                                                                                    i.content()))
                                                            ? ConfigChangeType.SAME
                                                            : ConfigChangeType.MODIFIED);
                                })
                        .toList());
    }

    @Transactional
    public void apply(List<ConfigItem> items, ConfigApplyMode mode) {
        if (mode != ConfigApplyMode.ADD_AND_UPDATE)
            throw new ConfigPackageInvalidException("签名策略应用模式无效");
        for (var item : items) {
            validate(item);
            var c = item.content();
            String purpose = (String) c.getOrDefault("purpose", item.code());
            String type = (String) c.get("docType");
            var actor = identity.current();
            var now = OffsetDateTime.now(clock);
            jdbc.update(
                    "insert into sys.aud_signature_policy(id,created_at,created_by,updated_at,updated_by,purpose,doc_type,level,allow_sample,statement,remark) values(?,?,?,?,?,?,?,?,?,?,?) on conflict(purpose,doc_type) do update set level=excluded.level,allow_sample=excluded.allow_sample,statement=excluded.statement,remark=excluded.remark,updated_at=excluded.updated_at,updated_by=excluded.updated_by,version=sys.aud_signature_policy.version+1",
                    ids.newId(),
                    now,
                    actor.userId(),
                    now,
                    actor.userId(),
                    purpose,
                    type,
                    c.get("level"),
                    c.get("allowSample"),
                    c.get("statement"),
                    c.get("remark"));
            audit.log(
                    new AuditCommand(
                            "CONFIG",
                            "audit.signature-policy.apply",
                            "audit",
                            null,
                            null,
                            actor.userId(),
                            null,
                            "导入签名策略",
                            Map.of("policyCode", item.code())));
        }
    }

    private void validate(ConfigItem item) {
        var c = item.content();
        Object purpose = c.getOrDefault("purpose", item.code()),
                type = c.get("docType"),
                level = c.get("level");
        if (!(purpose instanceof String p)
                || !p.matches("[A-Z][A-Z0-9_]{0,31}")
                || (type != null
                        && (!(type instanceof String t) || !t.matches("[A-Z][A-Z0-9_]{0,39}")))
                || !(level instanceof String levelCode)
                || !Set.of("SESSION", "REAUTH", "REAUTH_INK").contains(levelCode)
                || !(c.get("allowSample") instanceof Boolean)
                || !item.code().equals(key(p, (String) type)))
            throw new ConfigPackageInvalidException("签名策略格式无效");
        for (String k : List.of("statement", "remark")) {
            Object v = c.get(k);
            // hardcode-ok: P4 的声明及备注列为 varchar(200)，这是存储格式限制。
            if (v != null && (!(v instanceof String text) || text.length() > 200))
                throw new ConfigPackageInvalidException("签名声明或备注过长");
        }
    }

    private static String key(String purpose, String type) {
        return type == null ? purpose : purpose + "@" + type;
    }
}
