package com.plant.eam.approval.app;

import com.plant.eam.common.api.BizException;
import com.plant.eam.iam.api.UserQueryApi;
import com.plant.eam.iam.api.UserRef;
import java.time.Clock;
import java.time.OffsetDateTime;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

/** Applies one direct, active delegation without following delegation chains. */
@Component
public class ApprovalDelegationResolver {

    private final JdbcTemplate jdbcTemplate;
    private final UserQueryApi userQueryApi;
    private final Clock clock;

    public ApprovalDelegationResolver(
            JdbcTemplate jdbcTemplate, UserQueryApi userQueryApi, Clock clock) {
        this.jdbcTemplate = jdbcTemplate;
        this.userQueryApi = userQueryApi;
        this.clock = clock;
    }

    public ApproverResolution apply(
            List<UserRef> candidates,
            boolean nodeFallbackUsed,
            boolean administratorFallbackUsed,
            String docType) {
        OffsetDateTime now = OffsetDateTime.now(clock);
        List<Delegation> active =
                jdbcTemplate.query(
                        "select id, from_user_id, to_user_id, doc_types from wf.apv_delegation where status = 'ACTIVE' and start_at <= ? and end_at > ?",
                        (rs, rowNum) -> {
                            java.sql.Array sqlArray = rs.getArray("doc_types");
                            List<String> docTypes =
                                    sqlArray == null
                                            ? null
                                            : List.of((String[]) sqlArray.getArray());
                            return new Delegation(
                                    rs.getObject("id", UUID.class),
                                    rs.getObject("from_user_id", UUID.class),
                                    rs.getObject("to_user_id", UUID.class),
                                    docTypes);
                        },
                        now,
                        now);
        Map<UUID, List<Delegation>> bySource = new LinkedHashMap<>();
        for (Delegation delegation : active) {
            if (delegation.docTypes() == null || delegation.docTypes().contains(docType)) {
                bySource.computeIfAbsent(delegation.fromUserId(), ignored -> new ArrayList<>())
                        .add(delegation);
            }
        }

        Map<UUID, UserRef> resolved = new LinkedHashMap<>();
        Map<UUID, UUID> delegatedFrom = new LinkedHashMap<>();
        for (UserRef candidate : candidates) {
            List<Delegation> delegates = bySource.getOrDefault(candidate.id(), List.of());
            if (delegates.size() > 1) {
                throw new BizException(
                        com.plant.eam.approval.domain.ApprovalErrors.DELEGATION_CONFLICT);
            }
            if (delegates.isEmpty()) {
                resolved.putIfAbsent(candidate.id(), candidate);
                continue;
            }
            UUID delegateId = delegates.getFirst().toUserId();
            UserRef delegate = userQueryApi.user(delegateId).filter(UserRef::active).orElse(null);
            if (delegate == null) continue;
            resolved.putIfAbsent(delegate.id(), delegate);
            delegatedFrom.putIfAbsent(delegate.id(), candidate.id());
        }
        return new ApproverResolution(
                List.copyOf(resolved.values()),
                nodeFallbackUsed,
                administratorFallbackUsed,
                delegatedFrom);
    }

    private record Delegation(UUID id, UUID fromUserId, UUID toUserId, List<String> docTypes) {}
}
