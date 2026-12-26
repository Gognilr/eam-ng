package com.plant.eam.print.app;

import com.plant.eam.audit.api.*;
import com.plant.eam.authz.api.*;
import com.plant.eam.common.*;
import com.plant.eam.common.api.BizException;
import com.plant.eam.common.security.UserPrincipal;
import com.plant.eam.print.api.*;
import com.plant.eam.print.domain.PrintErrors;
import com.plant.eam.print.spi.LabelDataProvider;
import com.plant.eam.print.spi.PrintDataProvider;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.*;
import java.util.*;
import org.jsoup.nodes.Entities;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.core.type.TypeReference;
import tools.jackson.databind.*;

@Service
public class PrintService implements PrintApi {
    private final JdbcTemplate jdbc;
    private final ObjectMapper mapper;
    private final PrintTemplateEngine engine;
    private final PermissionApi permissions;
    private final DataScopeChecker scope;
    private final AuditApi audit;
    private final List<PrintDataProvider> providers;
    private final Ids ids;
    private final Clock clock;

    public PrintService(
            JdbcTemplate jdbc,
            ObjectMapper mapper,
            PrintTemplateEngine engine,
            PermissionApi permissions,
            DataScopeChecker scope,
            AuditApi audit,
            List<PrintDataProvider> providers,
            Ids ids,
            Clock clock) {
        this.jdbc = jdbc;
        this.mapper = mapper;
        this.engine = engine;
        this.permissions = permissions;
        this.scope = scope;
        this.audit = audit;
        this.providers = providers;
        this.ids = ids;
        this.clock = clock;
    }

    @Transactional(readOnly = true)
    public List<PrintTemplateView> templates(String docType, boolean admin) {
        actor();
        if (admin) requireAdmin();
        return jdbc.query(
                "select * from sys.prt_template where (?::varchar is null or doc_type=?) and (? or (enabled and current_version_id is not null)) order by code",
                this::template,
                docType,
                docType,
                admin);
    }

    @Transactional(readOnly = true)
    public PrintTemplateView detail(UUID id) {
        requireAdmin();
        return template(id, false);
    }

    @Transactional
    public PrintTemplateView create(
            String code, String name, String docType, String paper, String orientation) {
        UUID actor = requireAdmin();
        if (code == null
                || !code.matches("[A-Za-z][A-Za-z0-9_]{0,63}")
                || name == null
                || name.isBlank()
                || name.length() > 100 // hardcode-ok: prt_template.name 列长
                || docType == null
                || !docType.matches("[A-Z][A-Z0-9_]{0,39}")
                || !Set.of("A4", "A3", "A5", "LABEL_60X40", "LABEL_100X70").contains(paper)
                || !Set.of("PORTRAIT", "LANDSCAPE").contains(orientation))
            throw new BizException(PrintErrors.INVALID_TEMPLATE);
        UUID id = ids.newId();
        try {
            jdbc.update(
                    "insert into sys.prt_template(id,created_at,created_by,code,name,doc_type,paper,orientation) values(?,?,?,?,?,?,?,?)",
                    id,
                    OffsetDateTime.now(clock),
                    actor,
                    code,
                    name,
                    docType,
                    paper,
                    orientation);
        } catch (DataIntegrityViolationException ex) {
            throw new BizException(PrintErrors.STATE_CONFLICT);
        }
        insertDraft(id, 1, "", "", null, null, actor);
        log("print.template.create", id);
        return template(id, false);
    }

    @Transactional
    public PrintVersionView newDraft(UUID templateId) {
        UUID actor = requireAdmin();
        var template = template(templateId, true);
        if (jdbc.queryForObject(
                        "select count(*) from sys.prt_template_version where template_id=? and status='DRAFT'",
                        Integer.class,
                        templateId)
                > 0) throw new BizException(PrintErrors.STATE_CONFLICT);
        int next =
                jdbc.queryForObject(
                        "select coalesce(max(version_no),0)+1 from sys.prt_template_version where template_id=?",
                        Integer.class,
                        templateId);
        PrintVersionView previous =
                template.currentVersionId() == null
                        ? null
                        : version(template.currentVersionId(), false);
        UUID id =
                insertDraft(
                        templateId,
                        next,
                        previous == null ? "" : previous.html(),
                        previous == null ? "" : previous.css(),
                        previous == null ? null : mapper.valueToTree(previous.layout()),
                        previous == null ? null : mapper.valueToTree(previous.sampleModel()),
                        actor);
        log("print.version.create", id);
        return version(id, false);
    }

    @Transactional
    public PrintVersionView save(
            UUID versionId,
            int expectedVersion,
            String html,
            String css,
            JsonNode layout,
            JsonNode sampleModel) {
        UUID actor = requireAdmin();
        var current = version(versionId, true);
        if (!current.status().equals("DRAFT") || current.version() != expectedVersion)
            throw new BizException(PrintErrors.STATE_CONFLICT);
        PrintTemplateEngine.SanitizedTemplate sanitized;
        try {
            sanitized =
                    engine.sanitize(
                            layout != null && !layout.isNull() ? layoutHtml(layout) : html,
                            css == null ? "" : css);
            if (sampleModel != null && !sampleModel.isNull())
                engine.render(sanitized.html(), sanitized.css(), data(sampleModel));
        } catch (IllegalArgumentException ex) {
            throw new BizException(PrintErrors.INVALID_TEMPLATE);
        }
        jdbc.update(
                "update sys.prt_template_version set html=?,css=?,layout=?::jsonb,sample_model=?::jsonb,updated_at=?,updated_by=?,version=version+1 where id=? and version=? and status='DRAFT'",
                sanitized.html(),
                sanitized.css(),
                json(layout),
                json(sampleModel),
                OffsetDateTime.now(clock),
                actor,
                versionId,
                expectedVersion);
        log("print.version.save", versionId);
        return version(versionId, false);
    }

    @Transactional
    public PrintVersionView publish(UUID versionId, int expectedVersion) {
        UUID actor = requireAdmin();
        var preliminary = version(versionId, false);
        var parent = template(preliminary.templateId(), true);
        var current = version(versionId, true);
        if (!current.status().equals("DRAFT")
                || current.version() != expectedVersion
                || current.html().isBlank()) throw new BizException(PrintErrors.STATE_CONFLICT);
        if (parent.currentVersionId() != null)
            jdbc.update(
                    "update sys.prt_template_version set status='RETIRED',updated_at=?,updated_by=?,version=version+1 where id=? and status='PUBLISHED'",
                    OffsetDateTime.now(clock),
                    actor,
                    parent.currentVersionId());
        jdbc.update(
                "update sys.prt_template_version set status='PUBLISHED',published_at=?,updated_at=?,updated_by=?,version=version+1 where id=? and version=?",
                OffsetDateTime.now(clock),
                OffsetDateTime.now(clock),
                actor,
                versionId,
                expectedVersion);
        jdbc.update(
                "update sys.prt_template set current_version_id=?,updated_at=?,updated_by=?,version=version+1 where id=?",
                versionId,
                OffsetDateTime.now(clock),
                actor,
                parent.id());
        log("print.version.publish", versionId);
        return version(versionId, false);
    }

    @Transactional(readOnly = true)
    public String preview(UUID versionId) {
        requireAdmin();
        var current = version(versionId, false);
        try {
            return engine.render(
                    current.html(),
                    current.css(),
                    current.sampleModel() == null ? Map.of() : current.sampleModel());
        } catch (IllegalArgumentException ex) {
            throw new BizException(PrintErrors.INVALID_TEMPLATE);
        }
    }

    @Transactional(readOnly = true)
    public PrintModelView model(String templateCode, UUID docId) {
        UUID actor = actor();
        var templates =
                jdbc.query(
                        "select * from sys.prt_template where code=? and enabled and current_version_id is not null",
                        this::template,
                        templateCode);
        if (templates.size() != 1) throw new BizException(PrintErrors.NOT_FOUND);
        var template = templates.getFirst();
        var provider = provider(templateCode, template.docType());
        if (provider instanceof LabelDataProvider label) label.requirePermission(actor);
        scope.requireRead(template.docType(), docId);
        var version = version(template.currentVersionId(), false);
        if (provider instanceof LabelDataProvider) {
            if (!template.id().equals(version.templateId())
                    || !"PUBLISHED".equals(version.status())
                    || version.publishedAt() == null
                    || version.html().isBlank()) throw new BizException(PrintErrors.NOT_FOUND);
            if (Arrays.stream(LabelPdfRenderer.Paper.values())
                    .noneMatch(p -> p.name().equals(template.paper())))
                throw new BizException(PrintErrors.INVALID_TEMPLATE);
        }
        JsonNode model = provider.model(docId);
        try {
            return new PrintModelView(
                    template.code(),
                    version.id(),
                    version.versionNo(),
                    template.docType(),
                    docId,
                    template.paper(),
                    template.orientation(),
                    version.html(),
                    version.css(),
                    data(model),
                    engine.render(version.html(), version.css(), data(model)));
        } catch (IllegalArgumentException ex) {
            throw new BizException(PrintErrors.INVALID_TEMPLATE);
        }
    }

    private PrintDataProvider provider(String templateCode, String docType) {
        var matches = providers.stream().filter(p -> docType.equals(p.docType())).toList();
        if (matches.size() != 1) throw new BizException(PrintErrors.NOT_FOUND);
        var provider = matches.getFirst();
        // B01 §3.6：既不允许用同类其他模板读取标签，也不允许标签模板改绑其他提供方。
        if (provider instanceof LabelDataProvider label
                ? !label.template().name().equals(templateCode)
                : LabelFields.isLabel(templateCode)) throw new BizException(PrintErrors.NOT_FOUND);
        return provider;
    }

    boolean labelReadable(UUID owner, String templateCode, String docType, UUID docId) {
        try {
            return owner.equals(actor()) && provider(templateCode, docType).model(docId) != null;
        } catch (BizException denied) {
            return false;
        }
    }

    @Transactional(readOnly = true)
    public PrintModelView mobileModel(String docType, UUID docId, String templateCode) {
        var matching = templates(docType, false);
        if (templateCode == null) {
            if (matching.isEmpty()) throw new BizException(PrintErrors.NOT_FOUND);
            if (matching.size() != 1) throw new BizException(PrintErrors.STATE_CONFLICT);
            templateCode = matching.getFirst().code();
        }
        String selected = templateCode;
        if (matching.stream().noneMatch(t -> t.code().equals(selected)))
            throw new BizException(PrintErrors.NOT_FOUND);
        return model(selected, docId);
    }

    private UUID insertDraft(
            UUID parent,
            int number,
            String html,
            String css,
            JsonNode layout,
            JsonNode sample,
            UUID actor) {
        UUID id = ids.newId();
        jdbc.update(
                "insert into sys.prt_template_version(id,created_at,created_by,template_id,version_no,html,css,layout,sample_model) values(?,?,?,?,?,?,?,?::jsonb,?::jsonb)",
                id,
                OffsetDateTime.now(clock),
                actor,
                parent,
                number,
                html,
                css,
                json(layout),
                json(sample));
        return id;
    }

    private PrintTemplateView template(UUID id, boolean lock) {
        List<PrintTemplateView> found =
                lock
                        ? jdbc.query(
                                "select * from sys.prt_template where id=? for update",
                                this::template,
                                id)
                        : jdbc.query(
                                "select * from sys.prt_template where id=?", this::template, id);
        if (found.size() != 1) throw new BizException(PrintErrors.NOT_FOUND);
        var t = found.getFirst();
        var versions =
                jdbc.query(
                        "select * from sys.prt_template_version where template_id=? order by version_no desc",
                        this::version,
                        id);
        return new PrintTemplateView(
                t.id(),
                t.code(),
                t.name(),
                t.docType(),
                t.paper(),
                t.orientation(),
                t.currentVersionId(),
                t.version(),
                t.enabled(),
                versions,
                permissions.has(actor(), "sys:print:edit")
                                && versions.stream().noneMatch(v -> "DRAFT".equals(v.status()))
                        ? List.of("new-draft")
                        : List.of());
    }

    private PrintTemplateView template(ResultSet rs, int row) throws SQLException {
        return new PrintTemplateView(
                rs.getObject("id", UUID.class),
                rs.getString("code"),
                rs.getString("name"),
                rs.getString("doc_type"),
                rs.getString("paper"),
                rs.getString("orientation"),
                rs.getObject("current_version_id", UUID.class),
                rs.getInt("version"),
                rs.getBoolean("enabled"),
                List.of(),
                List.of());
    }

    private PrintVersionView version(UUID id, boolean lock) {
        List<PrintVersionView> found =
                lock
                        ? jdbc.query(
                                "select * from sys.prt_template_version where id=? for update",
                                this::version,
                                id)
                        : jdbc.query(
                                "select * from sys.prt_template_version where id=?",
                                this::version,
                                id);
        if (found.size() != 1) throw new BizException(PrintErrors.NOT_FOUND);
        return found.getFirst();
    }

    private PrintVersionView version(ResultSet rs, int row) throws SQLException {
        return new PrintVersionView(
                rs.getObject("id", UUID.class),
                rs.getObject("template_id", UUID.class),
                rs.getInt("version_no"),
                rs.getInt("version"),
                rs.getString("status"),
                rs.getString("html"),
                Optional.ofNullable(rs.getString("css")).orElse(""),
                parseObject(rs.getString("layout")),
                parseObject(rs.getString("sample_model")),
                rs.getObject("published_at", OffsetDateTime.class),
                rs.getString("status").equals("DRAFT") ? List.of("save", "publish") : List.of());
    }

    private Map<String, Object> parseObject(String value) {
        return value == null ? null : data(mapper.readTree(value));
    }

    private String json(JsonNode value) {
        return value == null || value.isNull() ? null : mapper.writeValueAsString(value);
    }

    private Map<String, Object> data(JsonNode value) {
        if (value == null || !value.isObject()) throw new IllegalArgumentException("打印模板模型必须为对象");
        return mapper.convertValue(value, new TypeReference<Map<String, Object>>() {});
    }

    private String layoutHtml(JsonNode layout) {
        if (!layout.isObject() || !layout.path("sections").isArray())
            throw new IllegalArgumentException("打印模板布局无效");
        StringBuilder html = new StringBuilder();
        for (JsonNode section : layout.path("sections")) {
            if (!section.isObject() || !section.path("fields").isArray())
                throw new IllegalArgumentException("打印模板布局无效");
            html.append("<h2>").append(label(section.path("title"))).append("</h2><table><tbody>");
            for (JsonNode field : section.path("fields")) {
                String path = field.path("path").asString();
                if (!path.matches("[A-Za-z_][A-Za-z0-9_]*(?:\\.[A-Za-z_][A-Za-z0-9_]*)*"))
                    throw new IllegalArgumentException("打印模板字段路径无效");
                html.append("<tr><th>")
                        .append(label(field.path("label")))
                        .append("</th><td>{{")
                        .append(path)
                        .append("}}</td></tr>");
            }
            html.append("</tbody></table>");
        }
        return html.toString();
    }

    private String label(JsonNode value) {
        if (!value.isString() || value.asString().contains("{{"))
            throw new IllegalArgumentException("打印模板字段名称无效");
        return Entities.escape(value.asString());
    }

    private UUID actor() {
        var authentication = SecurityContextHolder.getContext().getAuthentication();
        if (authentication == null
                || !authentication.isAuthenticated()
                || !(authentication.getPrincipal() instanceof UserPrincipal p))
            throw new BizException(CommonErrors.AUTHENTICATION_REQUIRED);
        return p.userId();
    }

    private UUID requireAdmin() {
        UUID actor = actor();
        if (!permissions.has(actor, "sys:print:edit"))
            throw new BizException(PrintErrors.PERMISSION_DENIED);
        return actor;
    }

    private void log(String action, UUID id) {
        audit.log(
                new AuditCommand(
                        "CONFIG",
                        action,
                        "print",
                        "PRINT_TEMPLATE",
                        id,
                        actor(),
                        null,
                        "打印模板配置变更",
                        Map.of()));
    }
}
