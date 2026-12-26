package com.plant.eam.sync.app;

import com.plant.eam.common.api.BizException;
import com.plant.eam.common.api.ModuleStatusApi;
import com.plant.eam.common.module.EamModule;
import com.plant.eam.common.module.ModuleSyncDatasetDef;
import com.plant.eam.common.module.SyncDatasetKind;
import com.plant.eam.common.module.SyncDatasetProvider;
import com.plant.eam.common.module.SyncExecutionContext;
import com.plant.eam.common.security.UserPrincipal;
import com.plant.eam.config.api.ParamApi;
import com.plant.eam.iam.api.MobileIdentityApi;
import com.plant.eam.iam.api.MobileIdentityApi.MobileTerminal;
import com.plant.eam.sync.app.SyncContracts.DatasetResult;
import com.plant.eam.sync.app.SyncContracts.DatasetRow;
import com.plant.eam.sync.app.SyncContracts.DeviceStatusCommand;
import com.plant.eam.sync.app.SyncContracts.OperationCommand;
import com.plant.eam.sync.app.SyncContracts.OperationLogView;
import com.plant.eam.sync.app.SyncContracts.OperationResult;
import com.plant.eam.sync.app.SyncContracts.PullCommand;
import com.plant.eam.sync.app.SyncContracts.PullResult;
import com.plant.eam.sync.app.SyncContracts.PushCommand;
import com.plant.eam.sync.app.SyncContracts.PushResult;
import com.plant.eam.sync.domain.SyncErrors;
import java.math.BigInteger;
import java.time.Clock;
import java.time.OffsetDateTime;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import java.util.UUID;
import java.util.regex.Pattern;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.GrantedAuthority;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.ObjectMapper;

@Service
public class SyncService {

    private static final int MAX_DATASET_ROWS = 1000;
    private static final int MAX_OPERATIONS = 50; // hardcode-ok: Q-231 固定同步协议资源上限
    private static final int MAX_OPERATION_LOG_LIMIT = 200; // hardcode-ok: P4 6.5 运维上传记录分页上限
    private static final int VERSION_PART_COUNT = 3; // hardcode-ok: Q-217 规定严格三段数字版本
    private static final Pattern VERSION_PATTERN = Pattern.compile("[0-9]+\\.[0-9]+\\.[0-9]+");

    private final List<EamModule> modules;
    private final ModuleStatusApi moduleStatus;
    private final SyncProviderRegistry providers;
    private final MobileIdentityApi mobileIdentity;
    private final ParamApi parameters;
    private final SyncOperationProcessor operationProcessor;
    private final SyncOperationFailureRecorder failureRecorder;
    private final SyncRequestHasher requestHasher;
    private final SyncOperationLogRepository operationLogs;
    private final Clock clock;
    private final ObjectMapper objectMapper;

    public SyncService(
            List<EamModule> modules,
            ModuleStatusApi moduleStatus,
            SyncProviderRegistry providers,
            MobileIdentityApi mobileIdentity,
            ParamApi parameters,
            SyncOperationProcessor operationProcessor,
            SyncOperationFailureRecorder failureRecorder,
            SyncRequestHasher requestHasher,
            SyncOperationLogRepository operationLogs,
            Clock clock,
            ObjectMapper objectMapper) {
        this.modules = List.copyOf(modules);
        this.moduleStatus = moduleStatus;
        this.providers = providers;
        this.mobileIdentity = mobileIdentity;
        this.parameters = parameters;
        this.operationProcessor = operationProcessor;
        this.failureRecorder = failureRecorder;
        this.requestHasher = requestHasher;
        this.operationLogs = operationLogs;
        this.clock = clock;
        this.objectMapper = objectMapper;
    }

    @Transactional
    public PullResult pull(PullCommand command) {
        OffsetDateTime serverTime = OffsetDateTime.now(clock);
        MobileTerminal terminal = mobileIdentity.currentTerminal();
        requireUserScope();
        String minimumVersion = parameters.requiredValue("sync.min-app-version");
        int[] minimum = parseVersion(minimumVersion, false);
        int[] client = parseVersion(command.appVersion(), true);
        if (compareVersions(client, minimum) < 0) {
            throw new BizException(SyncErrors.APP_VERSION_UNSUPPORTED);
        }

        UserPrincipal user = currentUser();
        SyncExecutionContext context = context(user, terminal);
        List<String> datasetCodes = selectedDatasets(command, terminal.deviceKind());
        List<SyncProviderRegistry.DatasetBinding> bindings =
                datasetCodes.stream()
                        .map(code -> providers.dataset(code, terminal.deviceKind()))
                        .toList();
        Long globalHighWatermark =
                bindings.stream()
                                .anyMatch(
                                        binding ->
                                                binding.definition().kind()
                                                        == SyncDatasetKind.INCREMENTAL)
                        ? operationLogs.lockAndReadSyncSequenceHighWatermark()
                        : null;
        List<DatasetResult> results = new ArrayList<>();
        for (SyncProviderRegistry.DatasetBinding binding : bindings) {
            results.add(pullDataset(binding, command, context, globalHighWatermark));
        }

        Map<String, Boolean> moduleStates = moduleStates();
        List<String> permissions =
                SecurityContextHolder.getContext().getAuthentication().getAuthorities().stream()
                        .map(GrantedAuthority::getAuthority)
                        .distinct()
                        .sorted()
                        .toList();
        List<MobileIdentityApi.OfflineCredential> credentials =
                mobileIdentity.offlineCredentialsForCurrentTerminal();
        OffsetDateTime credentialsValidUntil = credentialValidityDeadline(terminal, serverTime);
        Long sharedSessionIdleSeconds = sharedSessionIdleSeconds(terminal);
        Map<String, Long> cursors = new LinkedHashMap<>();
        for (DatasetResult result : results) {
            if (result.cursor() != null) cursors.put(result.code(), result.cursor());
        }
        try {
            operationLogs.touchPull(
                    terminal.deviceId(),
                    user.userId(),
                    serverTime,
                    objectMapper.writeValueAsString(cursors),
                    command.appVersion());
        } catch (JacksonException exception) {
            throw new IllegalStateException("同步游标无法序列化", exception);
        }
        mobileIdentity.recordSyncForCurrentTerminal(command.appVersion(), serverTime);
        return new PullResult(
                serverTime,
                minimumVersion,
                moduleStates,
                permissions,
                credentials,
                credentialsValidUntil,
                sharedSessionIdleSeconds,
                results);
    }

    private Long sharedSessionIdleSeconds(MobileTerminal terminal) {
        if (!"SHARED".equals(terminal.mode())) return null;
        int idleMinutes = parameters.requiredInteger("iam.shared-device.idle-minutes");
        if (idleMinutes < 1) throw new IllegalStateException("共用终端空闲退出分钟数必须为正整数");
        return Math.multiplyExact((long) idleMinutes, 60L);
    }

    /** Q-633 先核回执能力，避免旧客户端将原拒绝误作成功。 */
    public static void requireReceiptVersion(Integer version) {
        if (!Integer.valueOf(3).equals(version)) {
            throw new BizException(SyncErrors.APP_VERSION_UNSUPPORTED);
        }
    }

    public PushResult push(PushCommand command) {
        if (command.operations().size() > MAX_OPERATIONS) {
            throw new IllegalArgumentException("每批最多上传 50 项操作");
        }
        MobileTerminal terminal = mobileIdentity.currentTerminal();
        int clockSkew = parameters.requiredInteger("sync.max-clock-skew-minutes");
        if (clockSkew < 1) throw new IllegalStateException("同步时钟偏差参数必须为正整数");
        List<OperationCommand> sorted =
                command.operations().stream()
                        .sorted(Comparator.comparingLong(OperationCommand::sequence))
                        .toList();
        List<OperationResult> results = new ArrayList<>();
        for (OperationCommand operation : sorted) {
            String hash = requestHasher.sha256(operation);
            try {
                results.add(operationProcessor.process(operation, terminal, hash, clockSkew));
            } catch (SyncOperationProcessor.PendingOperation uncertain) {
                results.add(uncertain.receipt);
            } catch (SyncOperationProcessor.RetryOperation retry) {
                results.add(retry.result());
            } catch (BizException failure) {
                if (failure.status().is5xxServerError() && !isFinalSyncFailure(failure.code())) {
                    results.add(
                            new OperationResult(
                                    operation.opId().toString(),
                                    "RETRY",
                                    failure.code(),
                                    failure.getMessage()));
                } else {
                    results.add(
                            failureRecorder.recordFailure(
                                    operation, terminal, hash, clockSkew, failure));
                }
            }
        }
        operationLogs.touchPush(terminal.deviceId(), OffsetDateTime.now(clock));
        return new PushResult(results);
    }

    @Transactional
    public void updateStatus(DeviceStatusCommand command) {
        if (command.pendingOps() < 0 || command.pendingFiles() < 0 || command.conflicts() < 0) {
            throw new IllegalArgumentException("同步状态计数不能为负数");
        }
        parseVersion(command.appVersion(), true);
        MobileTerminal terminal = mobileIdentity.currentTerminal();
        UserPrincipal user = currentUserOrNull();
        OffsetDateTime now = OffsetDateTime.now(clock);
        operationLogs.updateStatus(
                terminal.deviceId(),
                user == null ? null : user.userId(),
                now,
                command.pendingOps(),
                command.pendingFiles(),
                command.conflicts(),
                command.appVersion());
        mobileIdentity.recordSyncForCurrentTerminal(command.appVersion(), now);
    }

    @Transactional
    public void requestFullReset() {
        MobileTerminal terminal = mobileIdentity.currentTerminal();
        UserPrincipal user = currentUserOrNull();
        operationLogs.resetCursors(
                terminal.deviceId(),
                user == null ? null : user.userId(),
                OffsetDateTime.now(clock));
    }

    @Transactional
    public int cleanupTombstones() {
        OffsetDateTime cutoff = OffsetDateTime.now(clock).minusDays(90);
        return operationLogs.deleteOldTombstones(cutoff);
    }

    @Transactional(readOnly = true)
    public List<OperationLogView> operationsForDevice(UUID deviceId, int limit) {
        if (limit < 1 || limit > MAX_OPERATION_LOG_LIMIT)
            throw new IllegalArgumentException("limit 必须为 1 到 200");
        return operationLogs.byDevice(deviceId, limit);
    }

    private DatasetResult pullDataset(
            SyncProviderRegistry.DatasetBinding binding,
            PullCommand command,
            SyncExecutionContext context,
            Long globalHighWatermark) {
        ModuleSyncDatasetDef definition = binding.definition();
        SyncDatasetProvider provider = binding.provider();
        SyncDatasetProvider.Page page;
        long requestedCursor = 0L;
        if (definition.kind() == SyncDatasetKind.INCREMENTAL) {
            if (command.windowed().containsKey(definition.code())) {
                throw new BizException(SyncErrors.DATASET_PROVIDER_UNAVAILABLE);
            }
            requestedCursor = command.incremental().getOrDefault(definition.code(), 0L);
            if (requestedCursor < 0) {
                throw new BizException(SyncErrors.DATASET_PROVIDER_UNAVAILABLE);
            }
            if (globalHighWatermark == null) {
                throw new BizException(SyncErrors.DATASET_PROVIDER_UNAVAILABLE);
            }
            page =
                    provider.pullIncremental(
                            context, requestedCursor, globalHighWatermark, MAX_DATASET_ROWS);
        } else {
            if (command.incremental().containsKey(definition.code())) {
                throw new BizException(SyncErrors.DATASET_PROVIDER_UNAVAILABLE);
            }
            List<SyncDatasetProvider.LocalVersion> local =
                    command.windowed().getOrDefault(definition.code(), List.of()).stream()
                            .map(
                                    item ->
                                            new SyncDatasetProvider.LocalVersion(
                                                    item.id(), item.version()))
                            .toList();
            page = provider.pullWindowed(context, local, MAX_DATASET_ROWS);
        }
        if (page == null
                || !page.scopeVerified()
                || page.rows().size() > MAX_DATASET_ROWS
                || page.rows().stream()
                        .anyMatch(
                                row ->
                                        row.id() == null
                                                || row.version() < 0
                                                || row.syncSeq() < 0
                                                || row.fields() == null
                                                || !definition
                                                        .fields()
                                                        .containsAll(row.fields().keySet()))) {
            throw new BizException(SyncErrors.DEVICE_SCOPE_UNAVAILABLE);
        }
        if (definition.kind() == SyncDatasetKind.INCREMENTAL) {
            if (page.cursor() == null
                    || page.cursor() < requestedCursor
                    || page.cursor() > globalHighWatermark
                    || (page.hasMore()
                            && (page.cursor() <= requestedCursor
                                    || page.cursor() >= globalHighWatermark))
                    || (!page.hasMore() && !page.cursor().equals(globalHighWatermark))) {
                throw new BizException(SyncErrors.DEVICE_SCOPE_UNAVAILABLE);
            }
            List<SyncDatasetPageMerger.Tombstone> tombstones =
                    operationLogs.tombstones(
                            definition.code(),
                            requestedCursor,
                            page.cursor(),
                            MAX_DATASET_ROWS + 1);
            try {
                SyncDatasetPageMerger.Result merged =
                        SyncDatasetPageMerger.mergeIncremental(
                                page, tombstones, requestedCursor, MAX_DATASET_ROWS);
                List<DatasetRow> rows =
                        merged.rows().stream()
                                .map(
                                        row ->
                                                new DatasetRow(
                                                        row.id(),
                                                        row.version(),
                                                        row.syncSeq(),
                                                        row.fields()))
                                .toList();
                return new DatasetResult(
                        definition.code(),
                        rows,
                        merged.deletes(),
                        merged.cursor(),
                        merged.hasMore());
            } catch (IllegalArgumentException exception) {
                throw new BizException(SyncErrors.DEVICE_SCOPE_UNAVAILABLE);
            }
        }
        List<DatasetRow> rows =
                page.rows().stream()
                        .map(
                                row ->
                                        new DatasetRow(
                                                row.id(),
                                                row.version(),
                                                row.syncSeq(),
                                                row.fields()))
                        .toList();
        return new DatasetResult(
                definition.code(), rows, page.deletes(), page.cursor(), page.hasMore());
    }

    private List<String> selectedDatasets(PullCommand command, String deviceKind) {
        if (command.datasets() != null) {
            return command.datasets().stream().sorted().toList();
        }
        Set<String> codes = new TreeSet<>();
        for (EamModule module : modules) {
            for (ModuleSyncDatasetDef definition : module.syncDatasets()) {
                if (definition.terminalKinds().contains(deviceKind)) codes.add(definition.code());
            }
        }
        return List.copyOf(codes);
    }

    private Map<String, Boolean> moduleStates() {
        Map<String, Boolean> result = new LinkedHashMap<>();
        for (EamModule module : modules) {
            if (result.putIfAbsent(module.code(), moduleStatus.isEnabled(module.code())) != null) {
                throw new BizException(SyncErrors.DATASET_PROVIDER_UNAVAILABLE);
            }
        }
        return result;
    }

    private OffsetDateTime credentialValidityDeadline(
            MobileTerminal terminal, OffsetDateTime serverTime) {
        if ("PERSONAL".equals(terminal.mode())) return null;
        if (!"SHARED".equals(terminal.mode())) {
            throw new IllegalStateException("同步终端模式无效，拒绝计算离线凭据有效期");
        }
        int offlineHours = parameters.requiredInteger("iam.shared-device.offline-hours");
        if (offlineHours < 1) throw new IllegalStateException("共用终端离线凭据有效小时数必须为正整数");
        return serverTime.plusHours(offlineHours);
    }

    private void requireUserScope() {
        if (currentUserOrNull() == null || !mobileIdentity.currentUserWithinTerminalScope()) {
            throw new BizException(SyncErrors.DEVICE_SCOPE_UNAVAILABLE);
        }
    }

    private static UserPrincipal currentUser() {
        UserPrincipal user = currentUserOrNull();
        if (user == null) throw new BizException(SyncErrors.DEVICE_SCOPE_UNAVAILABLE);
        return user;
    }

    private static UserPrincipal currentUserOrNull() {
        Authentication authentication = SecurityContextHolder.getContext().getAuthentication();
        return authentication != null && authentication.getPrincipal() instanceof UserPrincipal user
                ? user
                : null;
    }

    private static SyncExecutionContext context(UserPrincipal user, MobileTerminal terminal) {
        return new SyncExecutionContext(
                user.userId(),
                user.personId(),
                user.orgUnitId(),
                terminal.deviceId(),
                terminal.ownerOrgId(),
                terminal.ownerUserId(),
                user.loginType(),
                terminal.deviceKind(),
                terminal.mode());
    }

    private static int[] parseVersion(String value, boolean clientVersion) {
        if (value == null || !VERSION_PATTERN.matcher(value).matches()) {
            if (clientVersion) throw new BizException(SyncErrors.APP_VERSION_INVALID);
            throw new IllegalStateException("sync.min-app-version 必须使用三段非负整数版本");
        }
        try {
            String[] parts = value.split("\\.");
            return new int[] {
                new BigInteger(parts[0]).intValueExact(),
                new BigInteger(parts[1]).intValueExact(),
                new BigInteger(parts[2]).intValueExact()
            };
        } catch (ArithmeticException exception) {
            if (clientVersion) throw new BizException(SyncErrors.APP_VERSION_INVALID);
            throw new IllegalStateException("sync.min-app-version 超出支持范围", exception);
        }
    }

    private static int compareVersions(int[] left, int[] right) {
        for (int index = 0; index < VERSION_PART_COUNT; index++) {
            int comparison = Integer.compare(left[index], right[index]);
            if (comparison != 0) return comparison;
        }
        return 0;
    }

    private static boolean isFinalSyncFailure(String code) {
        return SyncErrors.DATASET_PROVIDER_UNAVAILABLE.code().equals(code)
                || SyncErrors.OPERATION_HANDLER_UNAVAILABLE.code().equals(code)
                || SyncErrors.DEVICE_SCOPE_UNAVAILABLE.code().equals(code)
                || SyncErrors.OPERATION_ID_REUSED.code().equals(code);
    }
}
