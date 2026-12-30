package com.plant.eam.approval.app;

import com.plant.eam.approval.domain.ApprovalErrors;
import com.plant.eam.authz.api.PermissionApi;
import com.plant.eam.common.api.BizException;
import com.plant.eam.iam.api.UserQueryApi;
import com.plant.eam.iam.api.UserRef;
import com.plant.eam.org.api.OrgQueryApi;
import com.plant.eam.org.api.PersonRef;
import com.plant.eam.org.api.QualificationApi;
import java.time.Clock;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;
import tools.jackson.databind.JsonNode;

/** Resolves P2 strategies through the owning modules' query APIs. */
@Component
public class ApproverResolver implements com.plant.eam.approval.api.ApproverMatchApi {
    @Override
    public boolean matches(UUID actor, JsonNode strategies, Map<String, Object> facts) {
        return resolveRecipients(strategies, facts).stream()
                .anyMatch(user -> actor.equals(user.id()));
    }

    private static final String FLOW_ADMIN_PERMISSION = "sys:flow:admin";
    private static final ZoneId BUSINESS_ZONE = ZoneId.of("Asia/Shanghai");

    private final OrgQueryApi orgQueryApi;
    private final QualificationApi qualificationApi;
    private final UserQueryApi userQueryApi;
    private final PermissionApi permissionApi;
    private final Clock clock;
    private final ApprovalDelegationResolver delegationResolver;

    @Autowired
    public ApproverResolver(
            OrgQueryApi orgQueryApi,
            QualificationApi qualificationApi,
            UserQueryApi userQueryApi,
            PermissionApi permissionApi,
            Clock clock,
            ApprovalDelegationResolver delegationResolver) {
        this.orgQueryApi = orgQueryApi;
        this.qualificationApi = qualificationApi;
        this.userQueryApi = userQueryApi;
        this.permissionApi = permissionApi;
        this.clock = clock;
        this.delegationResolver = delegationResolver;
    }

    public ApproverResolver(
            OrgQueryApi orgQueryApi,
            QualificationApi qualificationApi,
            UserQueryApi userQueryApi,
            PermissionApi permissionApi,
            Clock clock) {
        this.orgQueryApi = orgQueryApi;
        this.qualificationApi = qualificationApi;
        this.userQueryApi = userQueryApi;
        this.permissionApi = permissionApi;
        this.clock = clock;
        this.delegationResolver = null;
    }

    public ApproverResolution resolve(
            JsonNode approvers,
            JsonNode fallback,
            boolean excludeApplicant,
            Map<String, Object> facts,
            UUID applicantUserId) {
        return resolve(null, approvers, fallback, excludeApplicant, facts, applicantUserId);
    }

    public ApproverResolution resolve(
            String docType,
            JsonNode approvers,
            JsonNode fallback,
            boolean excludeApplicant,
            Map<String, Object> facts,
            UUID applicantUserId) {
        UUID excluded = excludeApplicant ? applicantUserId : null;
        List<UserRef> primary = resolveStrategies(approvers, facts);
        primary = eligible(primary, excludeApplicant ? applicantUserId : null);
        ApproverResolution primaryResolution =
                applyDelegation(primary, false, false, docType, excluded);
        if (!primaryResolution.users().isEmpty()) return primaryResolution;

        List<UserRef> backup = resolveStrategies(fallback, facts);
        backup = eligible(backup, excludeApplicant ? applicantUserId : null);
        ApproverResolution backupResolution =
                applyDelegation(backup, true, false, docType, excluded);
        if (!backupResolution.users().isEmpty()) return backupResolution;

        List<UserRef> administrators =
                eligible(
                        permissionApi.usersWithPermission(FLOW_ADMIN_PERMISSION, null),
                        excludeApplicant ? applicantUserId : null);
        return applyDelegation(administrators, true, true, docType, excluded);
    }

    /** Resolves configured recipients without applicant exclusion, fallback, or task delegation. */
    public List<UserRef> resolveRecipients(JsonNode strategies, Map<String, Object> facts) {
        return List.copyOf(resolveStrategies(strategies, facts));
    }

    private ApproverResolution applyDelegation(
            List<UserRef> users,
            boolean nodeFallbackUsed,
            boolean administratorFallbackUsed,
            String docType,
            UUID excluded) {
        if (docType == null || delegationResolver == null) {
            return new ApproverResolution(users, nodeFallbackUsed, administratorFallbackUsed);
        }
        var result =
                delegationResolver.apply(
                        users, nodeFallbackUsed, administratorFallbackUsed, docType);
        if (excluded == null) return result;
        // Q-634：每一级先完成委托和回避，再决定是否进入下一层后备。
        var sources = new LinkedHashMap<>(result.delegatedFromUserIds());
        sources.remove(excluded);
        return new ApproverResolution(
                eligible(result.users(), excluded),
                nodeFallbackUsed,
                administratorFallbackUsed,
                sources);
    }

    private List<UserRef> resolveStrategies(JsonNode strategies, Map<String, Object> facts) {
        if (strategies == null || strategies.isNull() || !strategies.isArray()) {
            throw invalidStrategy();
        }
        Map<UUID, UserRef> resolved = new LinkedHashMap<>();
        for (JsonNode strategy : strategies) {
            if (!strategy.isObject()) throw invalidStrategy();
            String type = requiredString(strategy, "type");
            List<UserRef> matches =
                    switch (type) {
                        case "TERRITORY_DUTY" -> territoryDuty(strategy, facts);
                        case "SPECIALTY_ENGINEER" -> specialtyEngineers(strategy, facts);
                        case "QUALIFICATION" -> qualifiedPersons(strategy, facts);
                        case "ORG_LEVEL" -> orgLevel(strategy, facts);
                        case "ORG_DUTY" -> orgDuty(strategy);
                        case "SUPERVISOR" -> supervisor(strategy, facts);
                        case "FIELD" -> field(strategy, facts);
                        case "USERS" -> users(strategy);
                        default -> throw invalidStrategy();
                    };
            matches.stream()
                    .filter(UserRef::active)
                    .forEach(user -> resolved.putIfAbsent(user.id(), user));
        }
        return List.copyOf(resolved.values());
    }

    private List<UserRef> territoryDuty(JsonNode strategy, Map<String, Object> facts) {
        UUID orgId = requiredFactUuid(facts, requiredString(strategy, "orgField"));
        String type = requiredString(strategy, "orgType");
        String duty = requiredString(strategy, "dutyCode");
        return orgQueryApi
                .nearestWithType(orgId, type)
                .map(unit -> usersForPeople(orgQueryApi.personsWithDuty(unit.id(), duty)))
                .orElseGet(List::of);
    }

    private List<UserRef> specialtyEngineers(JsonNode strategy, Map<String, Object> facts) {
        String specialty = requiredFactString(facts, requiredString(strategy, "specialtyField"));
        String tag = requiredString(strategy, "orgTag");
        List<UserRef> result = new ArrayList<>();
        for (var unit : orgQueryApi.unitsWithTag(tag)) {
            result.addAll(usersForPeople(orgQueryApi.specialtyEngineers(specialty, unit.id())));
        }
        return result;
    }

    private List<UserRef> qualifiedPersons(JsonNode strategy, Map<String, Object> facts) {
        String qualification = requiredString(strategy, "qualType");
        String locationField = optionalString(strategy, "locationField");
        UUID locationId =
                locationField == null ? null : optionalFactUuid(facts, locationField).orElse(null);
        LocalDate today = LocalDate.ofInstant(clock.instant(), BUSINESS_ZONE);
        return usersForPeople(qualificationApi.qualifiedPersons(qualification, locationId, today));
    }

    private List<UserRef> orgLevel(JsonNode strategy, Map<String, Object> facts) {
        UUID orgId = requiredFactUuid(facts, requiredString(strategy, "orgField"));
        int levelsUp = requiredInt(strategy, "levelsUp");
        int minDutyRank = requiredInt(strategy, "minDutyRank");
        if (levelsUp < 0) throw invalidStrategy();
        UUID selected = ascend(orgId, levelsUp);
        return selected == null
                ? List.of()
                : usersForPeople(orgQueryApi.personsWithMinDutyRank(selected, minDutyRank));
    }

    private List<UserRef> orgDuty(JsonNode strategy) {
        String duty = requiredString(strategy, "dutyCode");
        String tag = optionalString(strategy, "orgTag");
        Optional<UUID> explicitOrg = optionalUuid(strategy, "orgId");
        if (tag == null && explicitOrg.isEmpty()) throw invalidStrategy();
        if (tag != null && explicitOrg.isPresent()) throw invalidStrategy();
        List<UUID> units =
                explicitOrg
                        .map(List::of)
                        .orElseGet(
                                () ->
                                        orgQueryApi.unitsWithTag(tag).stream()
                                                .map(unit -> unit.id())
                                                .toList());
        return units.stream()
                .flatMap(unitId -> orgQueryApi.personsWithDuty(unitId, duty).stream())
                .map(PersonRef::id)
                .map(this::userOfPerson)
                .flatMap(Optional::stream)
                .toList();
    }

    private List<UserRef> supervisor(JsonNode strategy, Map<String, Object> facts) {
        UUID orgId = requiredFactUuid(facts, requiredString(strategy, "orgField"));
        Set<UUID> visited = new java.util.HashSet<>();
        UUID selected = orgId;
        while (selected != null && visited.add(selected)) {
            Optional<UUID> postId = orgQueryApi.supervisorPost(selected);
            if (postId.isPresent()) {
                if (!orgQueryApi.activePost(postId.get())) return List.of();
                return usersForPeople(orgQueryApi.personsWithPost(postId.get()));
            }
            selected = orgQueryApi.unit(selected).parentId();
        }
        return List.of();
    }

    private List<UserRef> field(JsonNode strategy, Map<String, Object> facts) {
        UUID userId = requiredFactUuid(facts, requiredString(strategy, "field"));
        return userQueryApi.user(userId).filter(UserRef::active).stream().toList();
    }

    private List<UserRef> users(JsonNode strategy) {
        JsonNode values = strategy.path("userIds");
        if (!values.isArray()) throw invalidStrategy();
        List<UserRef> result = new ArrayList<>();
        for (JsonNode value : values) {
            UUID userId = parseUuid(value.asString());
            userQueryApi.user(userId).filter(UserRef::active).ifPresent(result::add);
        }
        return result;
    }

    private UUID ascend(UUID unitId, int levelsUp) {
        UUID selected = unitId;
        Set<UUID> visited = new java.util.HashSet<>();
        for (int level = 0; level <= levelsUp; level++) {
            if (selected == null || !visited.add(selected)) return null;
            var unit = orgQueryApi.unit(selected);
            if (level == levelsUp) return unit.id();
            selected = unit.parentId();
        }
        return null;
    }

    private List<UserRef> usersForPeople(List<PersonRef> people) {
        return people.stream()
                .filter(person -> "ACTIVE".equals(person.status()))
                .map(PersonRef::id)
                .map(this::userOfPerson)
                .flatMap(Optional::stream)
                .toList();
    }

    private Optional<UserRef> userOfPerson(UUID personId) {
        return userQueryApi.userOfPerson(personId).filter(UserRef::active);
    }

    private List<UserRef> eligible(List<UserRef> candidates, UUID excludedUserId) {
        Map<UUID, UserRef> result = new LinkedHashMap<>();
        for (UserRef candidate : candidates) {
            if (candidate.active()
                    && (excludedUserId == null || !excludedUserId.equals(candidate.id()))) {
                result.putIfAbsent(candidate.id(), candidate);
            }
        }
        return List.copyOf(result.values());
    }

    private UUID requiredFactUuid(Map<String, Object> facts, String key) {
        return optionalFactUuid(facts, key).orElseThrow(ApproverResolver::invalidStrategy);
    }

    private Optional<UUID> optionalFactUuid(Map<String, Object> facts, String key) {
        Object value = facts.get(key);
        if (value == null) return Optional.empty();
        return Optional.of(parseUuid(value.toString()));
    }

    private String requiredFactString(Map<String, Object> facts, String key) {
        Object value = facts.get(key);
        if (value == null || value.toString().isBlank()) throw invalidStrategy();
        return value.toString().strip();
    }

    private String requiredString(JsonNode object, String key) {
        String value = optionalString(object, key);
        if (value == null) throw invalidStrategy();
        return value;
    }

    private String optionalString(JsonNode object, String key) {
        JsonNode value = object.path(key);
        if (value.isMissingNode() || value.isNull()) return null;
        if (!value.isString() || value.asString().isBlank()) throw invalidStrategy();
        return value.asString().strip();
    }

    private int requiredInt(JsonNode object, String key) {
        JsonNode value = object.path(key);
        if (!value.isIntegralNumber() || !value.canConvertToInt()) throw invalidStrategy();
        return value.asInt();
    }

    private Optional<UUID> optionalUuid(JsonNode object, String key) {
        String value = optionalString(object, key);
        return value == null ? Optional.empty() : Optional.of(parseUuid(value));
    }

    private UUID parseUuid(String value) {
        try {
            return UUID.fromString(value);
        } catch (IllegalArgumentException exception) {
            throw invalidStrategy();
        }
    }

    private static BizException invalidStrategy() {
        return new BizException(ApprovalErrors.APPROVER_STRATEGY_INVALID);
    }
}
