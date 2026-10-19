package com.plant.eam.notify.app;

import com.plant.eam.authz.api.ParticipantApi;
import com.plant.eam.authz.api.PermissionApi;
import com.plant.eam.authz.api.UserScopeApi;
import com.plant.eam.common.api.BizException;
import com.plant.eam.common.security.DocScopeApi;
import com.plant.eam.common.security.DocumentScope;
import com.plant.eam.iam.api.UserQueryApi;
import com.plant.eam.iam.api.UserRef;
import com.plant.eam.notify.domain.NotifyErrors;
import com.plant.eam.org.api.OrgQueryApi;
import com.plant.eam.org.api.PersonRef;
import com.plant.eam.org.api.QualificationApi;
import java.time.Clock;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import org.springframework.stereotype.Component;
import tools.jackson.databind.JsonNode;

@Component
class NotifyRecipientResolver {
    private static final ZoneId BUSINESS_ZONE = ZoneId.of("Asia/Shanghai");

    private final OrgQueryApi orgs;
    private final QualificationApi qualifications;
    private final UserQueryApi users;
    private final ParticipantApi participants;
    private final PermissionApi permissions;
    private final UserScopeApi userScopes;
    private final List<DocScopeApi> documentScopes;
    private final Clock clock;

    NotifyRecipientResolver(
            OrgQueryApi orgs,
            QualificationApi qualifications,
            UserQueryApi users,
            ParticipantApi participants,
            PermissionApi permissions,
            UserScopeApi userScopes,
            List<DocScopeApi> documentScopes,
            Clock clock) {
        this.orgs = orgs;
        this.qualifications = qualifications;
        this.users = users;
        this.participants = participants;
        this.permissions = permissions;
        this.userScopes = userScopes;
        this.documentScopes = List.copyOf(documentScopes);
        this.clock = clock;
    }

    List<UserRef> resolve(
            JsonNode strategies, Map<String, Object> facts, String docType, UUID docId) {
        if (strategies == null || !strategies.isArray()) {
            throw new BizException(NotifyErrors.INVALID_CONFIGURATION);
        }
        Map<UUID, UserRef> result = new LinkedHashMap<>();
        for (JsonNode strategy : strategies) {
            if (strategy == null || !strategy.isObject() || !strategy.path("type").isTextual()) {
                throw new BizException(NotifyErrors.INVALID_CONFIGURATION);
            }
            List<UserRef> matches =
                    switch (strategy.path("type").asString()) {
                        case "TERRITORY_DUTY" -> territoryDuty(strategy, facts);
                        case "SPECIALTY_ENGINEER" -> specialtyEngineers(strategy, facts);
                        case "QUALIFICATION" -> qualified(strategy, facts);
                        case "ORG_LEVEL" -> orgLevel(strategy, facts);
                        case "ORG_DUTY" -> orgDuty(strategy);
                        case "SUPERVISOR" -> supervisor(strategy, facts);
                        case "FIELD" -> field(strategy, facts);
                        case "USERS" -> explicitUsers(strategy);
                        case "PARTICIPANT" ->
                                participants.users(
                                        docType,
                                        requiredDocId(docId),
                                        optionalString(strategy, "role"));
                        case "PERMISSION" -> permissionUsers(strategy, docType, docId);
                        default -> throw new BizException(NotifyErrors.INVALID_CONFIGURATION);
                    };
            matches.stream()
                    .filter(UserRef::active)
                    .forEach(user -> result.putIfAbsent(user.id(), user));
        }
        return List.copyOf(result.values());
    }

    private List<UserRef> territoryDuty(JsonNode strategy, Map<String, Object> facts) {
        UUID orgId = requiredUuidFact(facts, requiredString(strategy, "orgField"));
        String orgType = requiredString(strategy, "orgType");
        String duty = requiredString(strategy, "dutyCode");
        return orgs.nearestWithType(orgId, orgType)
                .map(unit -> usersForPeople(orgs.personsWithDuty(unit.id(), duty)))
                .orElseGet(List::of);
    }

    private List<UserRef> specialtyEngineers(JsonNode strategy, Map<String, Object> facts) {
        String specialty = requiredStringFact(facts, requiredString(strategy, "specialtyField"));
        String tag = requiredString(strategy, "orgTag");
        List<UserRef> result = new ArrayList<>();
        for (var unit : orgs.unitsWithTag(tag)) {
            result.addAll(usersForPeople(orgs.specialtyEngineers(specialty, unit.id())));
        }
        return result;
    }

    private List<UserRef> qualified(JsonNode strategy, Map<String, Object> facts) {
        String qualType = requiredString(strategy, "qualType");
        String locationField = optionalString(strategy, "locationField");
        UUID location = locationField == null ? null : optionalUuidFact(facts, locationField);
        LocalDate today = LocalDate.ofInstant(clock.instant(), BUSINESS_ZONE);
        return usersForPeople(qualifications.qualifiedPersons(qualType, location, today));
    }

    private List<UserRef> orgLevel(JsonNode strategy, Map<String, Object> facts) {
        UUID orgId = requiredUuidFact(facts, requiredString(strategy, "orgField"));
        int levels = requiredInt(strategy, "levelsUp");
        int minimumRank = requiredInt(strategy, "minDutyRank");
        if (levels < 0 || minimumRank < 0)
            throw new BizException(NotifyErrors.INVALID_CONFIGURATION);
        UUID selected = ascend(orgId, levels);
        return selected == null
                ? List.of()
                : usersForPeople(orgs.personsWithMinDutyRank(selected, minimumRank));
    }

    private List<UserRef> orgDuty(JsonNode strategy) {
        String duty = requiredString(strategy, "dutyCode");
        String tag = optionalString(strategy, "orgTag");
        UUID explicit = optionalUuid(strategy, "orgId");
        if ((tag == null) == (explicit == null))
            throw new BizException(NotifyErrors.INVALID_CONFIGURATION);
        List<UUID> units =
                explicit == null
                        ? orgs.unitsWithTag(tag).stream().map(unit -> unit.id()).toList()
                        : List.of(explicit);
        return units.stream()
                .flatMap(unit -> orgs.personsWithDuty(unit, duty).stream())
                .map(PersonRef::id)
                .map(users::userOfPerson)
                .flatMap(Optional::stream)
                .filter(UserRef::active)
                .toList();
    }

    private List<UserRef> supervisor(JsonNode strategy, Map<String, Object> facts) {
        UUID selected = requiredUuidFact(facts, requiredString(strategy, "orgField"));
        Set<UUID> visited = new LinkedHashSet<>();
        while (selected != null && visited.add(selected)) {
            Optional<UUID> postId = orgs.supervisorPost(selected);
            if (postId.isPresent()) {
                if (!orgs.activePost(postId.get())) return List.of();
                return usersForPeople(orgs.personsWithPost(postId.get()));
            }
            selected = orgs.unit(selected).parentId();
        }
        return List.of();
    }

    private List<UserRef> field(JsonNode strategy, Map<String, Object> facts) {
        UUID userId = requiredUuidFact(facts, requiredString(strategy, "field"));
        return users.user(userId).filter(UserRef::active).stream().toList();
    }

    private List<UserRef> explicitUsers(JsonNode strategy) {
        JsonNode ids = strategy.path("userIds");
        if (!ids.isArray()) throw new BizException(NotifyErrors.INVALID_CONFIGURATION);
        List<UserRef> result = new ArrayList<>();
        for (JsonNode id : ids) {
            if (!id.isTextual()) throw new BizException(NotifyErrors.INVALID_CONFIGURATION);
            users.user(UUID.fromString(id.asString()))
                    .filter(UserRef::active)
                    .ifPresent(result::add);
        }
        return result;
    }

    private List<UserRef> permissionUsers(JsonNode strategy, String docType, UUID docId) {
        if (docType == null || docId == null) return List.of();
        String permission = requiredString(strategy, "permissionCode");
        DocumentScope scope =
                documentScopes.stream()
                        .filter(provider -> provider.docType().equals(docType))
                        .findFirst()
                        .flatMap(provider -> provider.scopeOf(docId))
                        .orElse(null);
        if (scope == null) return List.of();
        Set<UUID> orgIds = scope.organizationScoped() ? scope.orgIds() : Set.of();
        List<UserRef> candidates = new ArrayList<>();
        if (orgIds.isEmpty()) {
            candidates.addAll(permissions.usersWithPermission(permission, null));
        } else {
            for (UUID orgId : orgIds)
                candidates.addAll(permissions.usersWithPermission(permission, orgId));
        }
        return candidates.stream()
                .filter(UserRef::active)
                .distinct()
                .filter(
                        user ->
                                userScopes
                                        .scopeOf(user.id(), docType, false)
                                        .includesDocument(docId, scope, false))
                .toList();
    }

    private List<UserRef> usersForPeople(List<PersonRef> people) {
        return people.stream()
                .filter(person -> "ACTIVE".equals(person.status()))
                .map(PersonRef::id)
                .map(users::userOfPerson)
                .flatMap(Optional::stream)
                .filter(UserRef::active)
                .toList();
    }

    private UUID ascend(UUID start, int levels) {
        UUID selected = start;
        Set<UUID> visited = new LinkedHashSet<>();
        for (int level = 0; level <= levels; level++) {
            if (selected == null || !visited.add(selected)) return null;
            var unit = orgs.unit(selected);
            if (level == levels) return unit.id();
            selected = unit.parentId();
        }
        return null;
    }

    private static UUID requiredDocId(UUID id) {
        if (id == null) throw new BizException(NotifyErrors.INVALID_CONFIGURATION);
        return id;
    }

    private static String requiredString(JsonNode node, String field) {
        String value = optionalString(node, field);
        if (value == null) throw new BizException(NotifyErrors.INVALID_CONFIGURATION);
        return value;
    }

    private static String optionalString(JsonNode node, String field) {
        JsonNode value = node.get(field);
        return value == null || value.isNull()
                ? null
                : value.isTextual() && !value.asString().isBlank() ? value.asString() : null;
    }

    private static int requiredInt(JsonNode node, String field) {
        JsonNode value = node.get(field);
        if (value == null || !value.canConvertToInt())
            throw new BizException(NotifyErrors.INVALID_CONFIGURATION);
        return value.intValue();
    }

    private static String requiredStringFact(Map<String, Object> facts, String field) {
        Object value = facts.get(field);
        if (value instanceof String text && !text.isBlank()) return text;
        throw new BizException(NotifyErrors.INVALID_CONFIGURATION);
    }

    private static UUID requiredUuidFact(Map<String, Object> facts, String field) {
        UUID value = optionalUuidFact(facts, field);
        if (value != null) return value;
        throw new BizException(NotifyErrors.INVALID_CONFIGURATION);
    }

    private static UUID optionalUuidFact(Map<String, Object> facts, String field) {
        Object value = facts.get(field);
        if (value instanceof UUID id) return id;
        if (value instanceof String text) return UUID.fromString(text);
        if (value == null) return null;
        throw new BizException(NotifyErrors.INVALID_CONFIGURATION);
    }

    private static UUID optionalUuid(JsonNode node, String field) {
        String value = optionalString(node, field);
        return value == null ? null : UUID.fromString(value);
    }
}
