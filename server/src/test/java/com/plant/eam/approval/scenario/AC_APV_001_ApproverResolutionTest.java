package com.plant.eam.approval.scenario;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import com.plant.eam.approval.app.ApproverResolver;
import com.plant.eam.authz.api.PermissionApi;
import com.plant.eam.iam.api.UserQueryApi;
import com.plant.eam.iam.api.UserRef;
import com.plant.eam.org.api.OrgQueryApi;
import com.plant.eam.org.api.OrgUnitRef;
import com.plant.eam.org.api.PersonRef;
import com.plant.eam.org.api.QualificationApi;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.ObjectMapper;

class AC_APV_001_ApproverResolutionTest {

    private final UUID ownerOrgId = UUID.fromString("00000000-0000-7000-8000-000000000001");
    private final UUID workshopId = UUID.fromString("00000000-0000-7000-8000-000000000002");
    private final UUID applicantUserId = UUID.fromString("00000000-0000-7000-8000-000000000003");
    private final UUID applicantPersonId = UUID.fromString("00000000-0000-7000-8000-000000000004");
    private final UUID backupPersonId = UUID.fromString("00000000-0000-7000-8000-000000000005");
    private final UUID backupUserId = UUID.fromString("00000000-0000-7000-8000-000000000006");

    @Test
    @DisplayName("AC-APV-001 属地负责人为申请人时排除本人并解析后备审批人")
    void excludesApplicantAndUsesFallbackApprover() {
        OrgQueryApi org = mock(OrgQueryApi.class);
        QualificationApi qualifications = mock(QualificationApi.class);
        UserQueryApi users = mock(UserQueryApi.class);
        PermissionApi permissions = mock(PermissionApi.class);
        when(org.nearestWithType(ownerOrgId, "WORKSHOP"))
                .thenReturn(Optional.of(unit(workshopId, null, "WORKSHOP")));
        when(org.unit(ownerOrgId)).thenReturn(unit(ownerOrgId, null, "DEPARTMENT"));
        when(org.personsWithDuty(workshopId, "WORKSHOP_DIRECTOR"))
                .thenReturn(List.of(person(applicantPersonId, ownerOrgId)));
        when(users.userOfPerson(applicantPersonId))
                .thenReturn(Optional.of(user(applicantUserId, applicantPersonId, ownerOrgId)));
        when(users.userOfPerson(backupPersonId))
                .thenReturn(Optional.of(user(backupUserId, backupPersonId, ownerOrgId)));
        when(org.personsWithMinDutyRank(ownerOrgId, 50))
                .thenReturn(List.of(person(backupPersonId, ownerOrgId)));

        ApproverResolver resolver = resolver(org, qualifications, users, permissions);
        List<UserRef> resolved =
                resolver.resolve(
                                mapper().valueToTree(
                                                List.of(
                                                        Map.of(
                                                                "type", "TERRITORY_DUTY",
                                                                "orgField", "ownerOrgId",
                                                                "orgType", "WORKSHOP",
                                                                "dutyCode", "WORKSHOP_DIRECTOR"))),
                                mapper().valueToTree(
                                                List.of(
                                                        Map.of(
                                                                "type",
                                                                "ORG_LEVEL",
                                                                "orgField",
                                                                "ownerOrgId",
                                                                "levelsUp",
                                                                0,
                                                                "minDutyRank",
                                                                50))),
                                true,
                                Map.of("ownerOrgId", ownerOrgId.toString()),
                                applicantUserId)
                        .users();

        assertThat(resolved).extracting(UserRef::id).containsExactly(backupUserId);
    }

    private ApproverResolver resolver(
            OrgQueryApi org,
            QualificationApi qualifications,
            UserQueryApi users,
            PermissionApi permissions) {
        return new ApproverResolver(
                org,
                qualifications,
                users,
                permissions,
                Clock.fixed(Instant.parse("2026-09-29T00:00:00Z"), ZoneOffset.UTC));
    }

    private ObjectMapper mapper() {
        return new ObjectMapper();
    }

    private static OrgUnitRef unit(UUID id, UUID parentId, String type) {
        return new OrgUnitRef(
                id, parentId, "/root/", 1, id.toString(), "单位", type, "ACTIVE", 0, Set.of());
    }

    private static PersonRef person(UUID id, UUID orgUnitId) {
        return new PersonRef(id, "人员", orgUnitId, "ACTIVE");
    }

    private static UserRef user(UUID id, UUID personId, UUID orgUnitId) {
        return new UserRef(id, personId, orgUnitId, null, true);
    }
}
