package com.plant.eam.ops.app;

import com.plant.eam.audit.api.AuditUsageApi;
import com.plant.eam.authz.api.PermissionApi;
import com.plant.eam.common.api.BizException;
import com.plant.eam.common.security.UserPrincipal;
import com.plant.eam.iam.api.IamUsageApi;
import com.plant.eam.ops.api.OpsUsageView;
import com.plant.eam.ops.domain.OpsErrors;
import com.plant.eam.ops.spi.UsageMetricProvider;
import java.time.*;
import java.util.*;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.stereotype.Service;

@Service
public class OpsUsageService {
    private static final Duration MAX_WINDOW =
            Duration.ofDays(366); // hardcode-ok: Q-201 统计查询资源上限，非默认业务周期
    private final IamUsageApi iam;
    private final AuditUsageApi audit;
    private final PermissionApi permissions;
    private final List<UsageMetricProvider> providers;

    public OpsUsageService(
            IamUsageApi iam,
            AuditUsageApi audit,
            PermissionApi permissions,
            List<UsageMetricProvider> providers) {
        this.iam = iam;
        this.audit = audit;
        this.permissions = permissions;
        this.providers = providers;
    }

    public OpsUsageView usage(OffsetDateTime from, OffsetDateTime to) {
        var auth = SecurityContextHolder.getContext().getAuthentication();
        if (auth == null
                || !(auth.getPrincipal() instanceof UserPrincipal actor)
                || !permissions.has(actor.userId(), "ops:usage:view"))
            throw new BizException(OpsErrors.PERMISSION_DENIED);
        if (from == null
                || to == null
                || !from.isBefore(to)
                || Duration.between(from, to).compareTo(MAX_WINDOW) > 0)
            throw new BizException(OpsErrors.INVALID_CONFIGURATION);
        var metrics =
                List.of(
                                "inspection.completion-rate",
                                "maintenance.closure-rate",
                                "processing.mean-hours")
                        .stream()
                        .map(
                                code -> {
                                    var matching =
                                            providers.stream()
                                                    .filter(p -> p.code().equals(code))
                                                    .toList();
                                    Double value =
                                            matching.size() == 1
                                                    ? matching.getFirst()
                                                            .value(actor.userId(), from, to)
                                                    : null;
                                    if (value != null
                                            && (!Double.isFinite(value)
                                                    || value < 0
                                                    || (code.endsWith("rate") && value > 1)))
                                        value = null;
                                    return new OpsUsageView.Metric(code, value != null, value);
                                })
                        .toList();
        return new OpsUsageView(
                from, to, iam.loginCounts(from, to), audit.operationCounts(from, to), metrics);
    }
}
