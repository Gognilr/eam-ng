package com.plant.eam.ops.app;

import com.plant.eam.audit.api.*;
import com.plant.eam.authz.api.PermissionApi;
import com.plant.eam.common.*;
import com.plant.eam.common.api.BizException;
import com.plant.eam.common.security.UserPrincipal;
import com.plant.eam.file.api.FileApi;
import com.plant.eam.ops.api.*;
import com.plant.eam.ops.domain.OpsErrors;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.*;
import java.util.*;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.databind.*;

@Service
public class FeedbackService {
    private static final int DESCRIPTION_LIMIT = 10000; // hardcode-ok: Q-199 输入资源上限
    private static final int RESOLUTION_LIMIT = 3000; // hardcode-ok: Q-199 输入资源上限
    private static final int LOG_LIMIT = 30; // hardcode-ok: Q-199 客户端记录资源上限
    private static final int ROUTE_LIMIT = 300; // hardcode-ok: P4 route 数据库列长
    private static final int PAGE_LIMIT = 500; // hardcode-ok: 反馈列表资源上限
    private final JdbcTemplate jdbc;
    private final PermissionApi permissions;
    private final FileApi files;
    private final AuditApi audit;
    private final Ids ids;
    private final Clock clock;
    private final ObjectMapper mapper;

    public FeedbackService(
            JdbcTemplate jdbc,
            PermissionApi permissions,
            FileApi files,
            AuditApi audit,
            Ids ids,
            Clock clock,
            ObjectMapper mapper) {
        this.jdbc = jdbc;
        this.permissions = permissions;
        this.files = files;
        this.audit = audit;
        this.ids = ids;
        this.clock = clock;
        this.mapper = mapper;
    }

    @Transactional
    public FeedbackView submit(FeedbackCommand command) {
        UUID actor = actor();
        if (command == null
                || command.channel() == null
                || !Set.of("WEB", "APP").contains(command.channel())
                || command.deviceId() != null
                || command.description() == null
                || command.description().isBlank()
                || command.description().length() > DESCRIPTION_LIMIT
                || (command.appVersion() != null
                        && !command.appVersion().matches("[A-Za-z0-9_.+-]{1,20}")))
            throw new BizException(OpsErrors.INVALID_FEEDBACK);
        String route = route(command.route());
        JsonNode log = sanitizeLog(mapper.valueToTree(command.clientLog()));
        if (command.screenshotFileId() != null) {
            var screenshot = files.uploaded(command.screenshotFileId());
            if (!Set.of("image/png", "image/jpeg", "image/webp").contains(screenshot.mimeType()))
                throw new BizException(OpsErrors.INVALID_FEEDBACK);
        }
        UUID id = ids.newId();
        var now = OffsetDateTime.now(clock);
        jdbc.update(
                "insert into sys.ops_feedback(id,created_at,created_by,user_id,channel,route,app_version,description,screenshot_file_id,client_log) values(?,?,?,?,?,?,?,?,?,?::jsonb)",
                id,
                now,
                actor,
                actor,
                command.channel(),
                route,
                command.appVersion(),
                command.description(),
                command.screenshotFileId(),
                mapper.writeValueAsString(log));
        if (command.screenshotFileId() != null)
            files.attachPrivate(command.screenshotFileId(), "OPS_FEEDBACK", id, "PHOTO");
        audit.log(
                new AuditCommand(
                        "OPERATION",
                        "ops.feedback.submit",
                        "ops",
                        "OPS_FEEDBACK",
                        id,
                        actor,
                        null,
                        "提交问题反馈",
                        Map.of("channel", command.channel())));
        return detail(id);
    }

    @Transactional(readOnly = true)
    public FeedbackView detail(UUID id) {
        UUID actor = actor();
        boolean handler = permissions.has(actor, "ops:feedback:handle");
        var found =
                jdbc.query(
                        "select * from sys.ops_feedback where id=? and (? or user_id=?)",
                        (rs, row) -> view(rs, handler),
                        id,
                        handler,
                        actor);
        if (found.size() != 1) throw new BizException(OpsErrors.NOT_FOUND);
        return found.getFirst();
    }

    @Transactional(readOnly = true)
    public List<FeedbackView> list(int limit) {
        UUID actor = actor();
        if (!permissions.has(actor, "ops:feedback:handle"))
            throw new BizException(OpsErrors.PERMISSION_DENIED);
        if (limit < 1 || limit > PAGE_LIMIT) throw new BizException(OpsErrors.INVALID_FEEDBACK);
        return jdbc.query(
                "select * from sys.ops_feedback order by created_at desc,id desc limit ?",
                (rs, row) -> view(rs, true),
                limit);
    }

    @Transactional
    public FeedbackView handle(UUID id, String action, int version, String resolution) {
        UUID actor = actor();
        if (!permissions.has(actor, "ops:feedback:handle"))
            throw new BizException(OpsErrors.PERMISSION_DENIED);
        var found =
                jdbc.query(
                        "select * from sys.ops_feedback where id=? for update",
                        (rs, row) -> view(rs, true),
                        id);
        if (found.size() != 1) throw new BizException(OpsErrors.NOT_FOUND);
        var current = found.getFirst();
        if (current.version() != version
                || current.availableActions().stream().noneMatch(a -> a.code().equals(action)))
            throw new BizException(OpsErrors.STATE_CONFLICT);
        if ((!action.equals("accept") && (resolution == null || resolution.isBlank()))
                || (resolution != null && resolution.length() > RESOLUTION_LIMIT))
            throw new BizException(OpsErrors.INVALID_FEEDBACK);
        String status =
                switch (action) {
                    case "accept" -> "ACCEPTED";
                    case "resolve" -> "RESOLVED";
                    case "reject" -> "REJECTED";
                    default -> throw new BizException(OpsErrors.STATE_CONFLICT);
                };
        jdbc.update(
                "update sys.ops_feedback set status=?,resolution=?,handled_by=?,updated_at=?,updated_by=?,version=version+1 where id=? and version=?",
                status,
                resolution,
                actor,
                OffsetDateTime.now(clock),
                actor,
                id,
                version);
        audit.log(
                new AuditCommand(
                        "OPERATION",
                        "ops.feedback." + action,
                        "ops",
                        "OPS_FEEDBACK",
                        id,
                        actor,
                        null,
                        "处理问题反馈",
                        Map.of("from", current.status(), "to", status)));
        return detail(id);
    }

    private FeedbackView view(ResultSet rs, boolean handler) throws SQLException {
        String status = rs.getString("status");
        List<FeedbackView.Action> actions =
                !handler
                        ? List.of()
                        : switch (status) {
                            case "NEW" ->
                                    List.of(
                                            new FeedbackView.Action("accept", "受理"),
                                            new FeedbackView.Action("reject", "拒绝"));
                            case "ACCEPTED" ->
                                    List.of(
                                            new FeedbackView.Action("resolve", "解决"),
                                            new FeedbackView.Action("reject", "拒绝"));
                            default -> List.of();
                        };
        return new FeedbackView(
                rs.getObject("id", UUID.class),
                rs.getObject("user_id", UUID.class),
                rs.getString("channel"),
                rs.getString("route"),
                rs.getString("app_version"),
                rs.getString("description"),
                rs.getObject("screenshot_file_id", UUID.class),
                mapper.readValue(
                        rs.getString("client_log"),
                        new tools.jackson.core.type.TypeReference<List<Map<String, Object>>>() {}),
                status,
                rs.getString("resolution"),
                rs.getObject("handled_by", UUID.class),
                rs.getObject("created_at", OffsetDateTime.class),
                rs.getInt("version"),
                actions);
    }

    private JsonNode sanitizeLog(JsonNode source) {
        var result = mapper.createArrayNode();
        if (source == null || source.isNull()) return result;
        if (!source.isArray() || source.size() > LOG_LIMIT)
            throw new BizException(OpsErrors.INVALID_FEEDBACK);
        for (var item : source) {
            if (!item.isObject()
                    || !Set.of("at", "actionCode", "route").containsAll(item.propertyNames()))
                throw new BizException(OpsErrors.INVALID_FEEDBACK);
            String at = item.path("at").asText(), action = item.path("actionCode").asText();
            if (!action.matches("[A-Za-z0-9_.:-]{1,100}"))
                throw new BizException(OpsErrors.INVALID_FEEDBACK);
            try {
                OffsetDateTime.parse(at);
            } catch (java.time.format.DateTimeParseException ex) {
                throw new BizException(OpsErrors.INVALID_FEEDBACK);
            }
            var safe = mapper.createObjectNode().put("at", at).put("actionCode", action);
            safe.put("route", route(item.path("route").asText()));
            result.add(safe);
        }
        return result;
    }

    private String route(String source) {
        if (source == null || source.isBlank()) return null;
        if (source.length() > ROUTE_LIMIT
                || !source.startsWith("/")
                || source.startsWith("//")
                || source.contains("\\")
                || source.chars().anyMatch(Character::isISOControl))
            throw new BizException(OpsErrors.INVALID_FEEDBACK);
        return source.split("[?#]", 2)[0];
    }

    private UUID actor() {
        var authentication = SecurityContextHolder.getContext().getAuthentication();
        if (authentication == null
                || !authentication.isAuthenticated()
                || !(authentication.getPrincipal() instanceof UserPrincipal user))
            throw new BizException(CommonErrors.AUTHENTICATION_REQUIRED);
        return user.userId();
    }
}
