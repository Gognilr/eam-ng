package com.plant.eam.lifecycle.app;

import com.plant.eam.audit.api.AuditApi;
import com.plant.eam.audit.api.AuditCommand;
import com.plant.eam.common.CommonErrors;
import com.plant.eam.common.api.BizException;
import com.plant.eam.iam.api.CurrentUser;
import com.plant.eam.iam.api.CurrentUserApi;
import com.plant.eam.lifecycle.api.DocTypeUpdate;
import com.plant.eam.lifecycle.api.DocTypeView;
import java.sql.Array;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
public class DocTypeService {

    private final JdbcTemplate jdbcTemplate;
    private final CurrentUserApi currentUserApi;
    private final AuditApi auditApi;

    public DocTypeService(
            JdbcTemplate jdbcTemplate, CurrentUserApi currentUserApi, AuditApi auditApi) {
        this.jdbcTemplate = jdbcTemplate;
        this.currentUserApi = currentUserApi;
        this.auditApi = auditApi;
    }

    @Transactional(readOnly = true)
    public List<DocTypeView> list() {
        return jdbcTemplate.query(
                """
                        select code, module_code, name, table_name, scope_org_fields, specialty_field,
                               domain_field, number_rule_code, ext_template_code, route_template,
                               attachment_category_codes, deprecated
                        from sys.lc_doc_type
                        order by code
                        """,
                (rs, rowNum) ->
                        new DocTypeView(
                                rs.getString("code"),
                                rs.getString("module_code"),
                                rs.getString("name"),
                                rs.getString("table_name"),
                                readArray(rs, "scope_org_fields"),
                                rs.getString("specialty_field"),
                                rs.getString("domain_field"),
                                rs.getString("number_rule_code"),
                                rs.getString("ext_template_code"),
                                rs.getString("route_template"),
                                readArray(rs, "attachment_category_codes"),
                                rs.getBoolean("deprecated")));
    }

    @Transactional
    public DocTypeView update(String code, DocTypeUpdate command) {
        DocTypeView before = find(code);
        if (before == null) throw new BizException(CommonErrors.NOT_FOUND);
        jdbcTemplate.update(
                """
                        update sys.lc_doc_type
                        set number_rule_code = ?, ext_template_code = ?
                        where code = ?
                        """,
                command.numberRuleCode(),
                command.extTemplateCode(),
                code);
        DocTypeView after = find(code);
        if (!Objects.equals(before.numberRuleCode(), after.numberRuleCode())
                || !Objects.equals(before.extTemplateCode(), after.extTemplateCode())) {
            CurrentUser current = currentUserApi.current();
            Map<String, Object> detail = new LinkedHashMap<>();
            detail.put("code", code);
            detail.put("oldNumberRuleCode", before.numberRuleCode());
            detail.put("newNumberRuleCode", after.numberRuleCode());
            detail.put("oldExtTemplateCode", before.extTemplateCode());
            detail.put("newExtTemplateCode", after.extTemplateCode());
            auditApi.log(
                    new AuditCommand(
                            "CONFIG",
                            "lifecycle.doc-type.update",
                            "lifecycle",
                            null,
                            null,
                            current.id(),
                            current.username(),
                            "已更新单据类型配置",
                            detail));
        }
        return after;
    }

    private DocTypeView find(String code) {
        List<DocTypeView> rows =
                jdbcTemplate.query(
                        """
                                select code, module_code, name, table_name, scope_org_fields, specialty_field,
                                       domain_field, number_rule_code, ext_template_code, route_template,
                                       attachment_category_codes, deprecated
                                from sys.lc_doc_type
                                where code = ?
                                """,
                        (rs, rowNum) ->
                                new DocTypeView(
                                        rs.getString("code"),
                                        rs.getString("module_code"),
                                        rs.getString("name"),
                                        rs.getString("table_name"),
                                        readArray(rs, "scope_org_fields"),
                                        rs.getString("specialty_field"),
                                        rs.getString("domain_field"),
                                        rs.getString("number_rule_code"),
                                        rs.getString("ext_template_code"),
                                        rs.getString("route_template"),
                                        readArray(rs, "attachment_category_codes"),
                                        rs.getBoolean("deprecated")),
                        code);
        return rows.stream().findFirst().orElse(null);
    }

    private static List<String> readArray(java.sql.ResultSet rs, String column)
            throws SQLException {
        Array array = rs.getArray(column);
        if (array == null) return List.of();
        try {
            Object values = array.getArray();
            List<String> result = new ArrayList<>();
            for (Object value : (Object[]) values) {
                result.add(value.toString());
            }
            return List.copyOf(result);
        } finally {
            array.free();
        }
    }
}
