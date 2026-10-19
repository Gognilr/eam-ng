package com.plant.eam.common.security;

import java.util.Collection;
import java.util.Comparator;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Collectors;

/** User's read or write grants for one document type. */
public final class ScopeFilter {

    private final UUID userId;
    private final String docType;
    private final List<ScopeGrant> grants;
    private final Set<UUID> participantDocIds;

    public ScopeFilter(
            UUID userId,
            String docType,
            Collection<ScopeGrant> grants,
            Collection<UUID> participantDocIds) {
        this.userId = userId;
        this.docType = docType;
        this.grants = List.copyOf(grants);
        this.participantDocIds = Set.copyOf(participantDocIds);
    }

    /** Compatibility constructor for organization-only callers. */
    public ScopeFilter(UUID userId, String docType, Set<UUID> orgIds, boolean allOrganizations) {
        this(
                userId,
                docType,
                List.of(new ScopeGrant(orgIds, allOrganizations, Set.of(), true, Set.of(), true)),
                Set.of());
    }

    public UUID userId() {
        return userId;
    }

    public String docType() {
        return docType;
    }

    public List<ScopeGrant> grants() {
        return grants;
    }

    public Set<UUID> participantDocIds() {
        return participantDocIds;
    }

    /** Union of organization identifiers for legacy organization-only filters. */
    public Set<UUID> orgIds() {
        return grants.stream()
                .flatMap(grant -> grant.orgIds().stream())
                .collect(Collectors.toUnmodifiableSet());
    }

    /** True if at least one grant covers every organization. */
    public boolean allOrganizations() {
        return grants.stream().anyMatch(ScopeGrant::allOrganizations);
    }

    /** Organization-only check retained for current organization module queries. */
    public boolean includes(UUID organizationId) {
        return grants.stream().anyMatch(grant -> grant.includesOrganization(organizationId));
    }

    public boolean includesDocument(UUID documentId, DocumentScope scope, boolean writeAccess) {
        if (!writeAccess && documentId != null && participantDocIds.contains(documentId)) {
            return true;
        }
        return grants.stream().anyMatch(grant -> grant.includesDocument(scope));
    }

    /** JSON value bound to PostgreSQL jsonb_to_recordset; this never becomes SQL text. */
    public String scopeGrantsJson() {
        return grants.stream()
                .map(
                        grant ->
                                "{\"all_organizations\":"
                                        + grant.allOrganizations()
                                        + ",\"org_ids\":"
                                        + jsonArray(
                                                grant.orgIds().stream()
                                                        .map(UUID::toString)
                                                        .toList())
                                        + ",\"all_specialties\":"
                                        + grant.allSpecialties()
                                        + ",\"specialty_codes\":"
                                        + jsonArray(grant.specialtyCodes())
                                        + ",\"all_domains\":"
                                        + grant.allDomains()
                                        + ",\"domain_codes\":"
                                        + jsonArray(grant.domainCodes())
                                        + "}")
                .collect(Collectors.joining(",", "[", "]"));
    }

    /** PostgreSQL uuid[] literal used as a bound value with an explicit uuid[] cast. */
    public String participantDocIdsArray() {
        return participantDocIds.stream()
                .map(UUID::toString)
                .sorted(Comparator.naturalOrder())
                .collect(Collectors.joining(",", "{", "}"));
    }

    private static String jsonArray(Collection<String> values) {
        return values.stream()
                .sorted()
                .map(ScopeFilter::jsonString)
                .collect(Collectors.joining(",", "[", "]"));
    }

    private static String jsonString(String value) {
        StringBuilder result = new StringBuilder(value.length() + 2).append('"');
        for (int index = 0; index < value.length(); index++) {
            char character = value.charAt(index);
            switch (character) {
                case '"' -> result.append("\\\"");
                case '\\' -> result.append("\\\\");
                case '\b' -> result.append("\\b");
                case '\f' -> result.append("\\f");
                case '\n' -> result.append("\\n");
                case '\r' -> result.append("\\r");
                case '\t' -> result.append("\\t");
                default -> {
                    if (character < 0x20) {
                        result.append(String.format("\\u%04x", (int) character));
                    } else {
                        result.append(character);
                    }
                }
            }
        }
        return result.append('"').toString();
    }
}
