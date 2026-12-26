package com.plant.eam.demo.app;

import com.plant.eam.authz.api.PermissionApi;
import com.plant.eam.authz.api.UserScopeApi;
import com.plant.eam.common.CommonErrors;
import com.plant.eam.common.api.BizException;
import com.plant.eam.common.module.ModuleSyncDatasetDef;
import com.plant.eam.common.module.SyncDatasetKind;
import com.plant.eam.common.module.SyncDatasetProvider;
import com.plant.eam.common.module.SyncExecutionContext;
import com.plant.eam.common.module.SyncOperationHandler;
import com.plant.eam.common.security.ScopeFilter;
import com.plant.eam.demo.app.DemoRequestService.CreateCommand;
import com.plant.eam.demo.app.DemoRequestService.DraftOrigin;
import com.plant.eam.iam.api.CurrentUserApi;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.UUID;
import org.springframework.context.annotation.Profile;
import org.springframework.stereotype.Component;
import tools.jackson.databind.JsonNode;

/** P5 §4.1 只接入示例草稿和创建页的审批人选项。身份、时间、事务与回执由 P4 统一编排。 */
@Component
@Profile({"dev", "test"})
public class DemoRequestSync implements SyncOperationHandler, SyncDatasetProvider {
    public static final ModuleSyncDatasetDef APPROVERS =
            new ModuleSyncDatasetDef(
                    "demo.approver",
                    SyncDatasetKind.WINDOWED,
                    "可新建示例草稿的用户可选的启用审批人",
                    Set.of("displayName"),
                    Set.of("EX_PHONE", "EX_PAD"));
    private static final Set<String> FIELDS = Set.of("title", "description", "approverUserId");
    // P5 §4.1：草稿号、操作号采用 UUIDv7，字段长度与在线新建请求一致。
    static final int UUID_V7_VERSION = 7;
    private static final int MAX_TITLE_LENGTH = 200;
    private static final int MAX_DESCRIPTION_LENGTH = 4000;

    private final DemoRequestService requests;
    private final CurrentUserApi users;
    private final PermissionApi permissions;
    private final UserScopeApi scopes;
    private final DemoDocScopeApi documents;

    public DemoRequestSync(
            DemoRequestService requests,
            CurrentUserApi users,
            PermissionApi permissions,
            UserScopeApi scopes,
            DemoDocScopeApi documents) {
        this.requests = requests;
        this.users = users;
        this.permissions = permissions;
        this.scopes = scopes;
        this.documents = documents;
    }

    @Override
    public String moduleCode() {
        return "demo";
    }

    @Override
    public String operationCode() {
        return "demo.request.create";
    }

    @Override
    public Set<String> allowedDeviceKinds() {
        return APPROVERS.terminalKinds();
    }

    @Override
    public String datasetCode() {
        return APPROVERS.code();
    }

    private boolean currentActor(SyncExecutionContext context) {
        var current = users.current();
        return current.id().equals(context.userId())
                && current.personId() != null
                && current.personId().equals(context.personId())
                && current.orgUnitId() != null
                && current.orgUnitId().equals(context.orgUnitId())
                && current.deviceId() != null
                && current.deviceId().equals(context.deviceId())
                && current.loginType() != null
                && current.loginType().equals(context.loginType())
                && !"OFFLINE_PIN".equals(context.loginType())
                && allowedDeviceKinds().contains(context.deviceKind())
                && context.deviceKind().equals(current.deviceKind());
    }

    private ScopeFilter creationScope(SyncExecutionContext context) {
        if (!permissions.has(context.userId(), "demo:request:create")) return null;
        var scope = scopes.scopeOf(context.userId(), documents.docType(), true);
        return scope.includes(context.orgUnitId()) ? scope : null;
    }

    @Override
    public ScopeDecision validateScope(SyncExecutionContext context, Operation operation) {
        if (!currentActor(context) || operation.entityId() == null)
            return new ScopeDecision(false, null, null);
        var scope = creationScope(context);
        // Q-633 已落库时必须按原单归属重新核权，不能只核当前组织。
        boolean allowed =
                scope != null
                        && documents
                                .scopeOf(operation.entityId())
                                .map(
                                        target ->
                                                scope.includesDocument(
                                                                operation.entityId(), target, true)
                                                        && permissions.has(
                                                                context.userId(),
                                                                "demo:request:view"))
                                .orElse(true);
        return new ScopeDecision(allowed, null, null);
    }

    @Override
    public Decision apply(SyncExecutionContext context, Operation operation, boolean timeSuspect) {
        return create(context, operation, operation.payload(), null);
    }

    Decision create(
            SyncExecutionContext context, Operation operation, JsonNode draft, DraftOrigin origin) {
        CreateCommand command = parse(draft);
        if (command == null
                || operation.entityId() == null
                || operation.entityId().version() != UUID_V7_VERSION
                || operation.opId().version() != UUID_V7_VERSION
                || new HashSet<>(operation.fileIds()).size() != operation.fileIds().size()
                || !validateScope(context, operation).allowed()
                || documents.scopeOf(operation.entityId()).isPresent()) {
            return new Decision(
                    Decision.Status.REJECTED, CommonErrors.VALIDATION_FAILED.code(), "示例草稿或照片编号无效");
        }
        var created = requests.createDraft(operation.entityId(), command, origin);
        if (created.error() != null) {
            return new Decision(
                    Decision.Status.REJECTED, created.error().code(), created.error().message());
        }
        // Q-637 绑定失败必须抛出，由同步事务整体回滚并保留待核尝试。
        for (UUID file : operation.fileIds()) {
            requests.attach(created.view().id(), file, "PHOTO");
        }
        return new Decision(Decision.Status.APPLIED, null, null);
    }

    private static CreateCommand parse(JsonNode input) {
        if (input == null
                || !input.isObject()
                || !FIELDS.containsAll(input.propertyNames())
                || !input.path("title").isTextual()
                || !input.path("approverUserId").isTextual()
                || (input.hasNonNull("description") && !input.path("description").isTextual()))
            return null;
        String title = input.get("title").asString();
        String description =
                input.hasNonNull("description") ? input.get("description").asString() : null;
        if (title.isBlank()
                || title.length() > MAX_TITLE_LENGTH
                || (description != null && description.length() > MAX_DESCRIPTION_LENGTH))
            return null;
        String raw = input.get("approverUserId").asString();
        try {
            UUID approver = UUID.fromString(raw);
            return approver.toString().equalsIgnoreCase(raw)
                    ? new CreateCommand(title, description, approver)
                    : null;
        } catch (IllegalArgumentException invalid) {
            return null;
        }
    }

    @Override
    public Page pullIncremental(
            SyncExecutionContext context, long cursor, long watermark, int limit) {
        throw new BizException(CommonErrors.BAD_REQUEST);
    }

    @Override
    public Page pullWindowed(
            SyncExecutionContext context, List<LocalVersion> localItems, int limit) {
        if (!currentActor(context)) return new Page(List.of(), List.of(), null, false, false);
        var local = new TreeMap<UUID, Long>();
        for (var item : localItems) {
            if (local.putIfAbsent(item.id(), item.version()) != null)
                throw new BizException(CommonErrors.BAD_REQUEST);
        }
        var rows = new ArrayList<Row>();
        boolean more = false;
        if (creationScope(context) != null) {
            for (var option : requests.approvers()) {
                Long held = local.remove(option.id());
                long version = displayVersion(option.displayName());
                if (held != null && held == version) continue;
                if (rows.size() == limit) {
                    more = true;
                    continue;
                }
                rows.add(
                        new Row(
                                option.id(),
                                version,
                                0,
                                Map.of("displayName", option.displayName())));
            }
        }
        // 仅剩本机持有、当前不可选的编号，删除也占用本页额度。
        var deletes = local.keySet().stream().limit(limit - rows.size()).toList();
        return new Page(rows, deletes, null, more || deletes.size() < local.size(), true);
    }

    // 选项接口不暴露账号版本。只比较下发字段的内容，改名会触发更新。
    private static long displayVersion(String name) {
        try {
            byte[] digest =
                    MessageDigest.getInstance("SHA-256")
                            .digest(name.getBytes(StandardCharsets.UTF_8));
            return ByteBuffer.wrap(digest).getLong() & Long.MAX_VALUE;
        } catch (NoSuchAlgorithmException impossible) {
            throw new IllegalStateException("JDK 不支持 SHA-256", impossible);
        }
    }
}
