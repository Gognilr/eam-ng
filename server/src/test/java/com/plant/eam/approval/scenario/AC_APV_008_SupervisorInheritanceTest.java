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

class AC_APV_008_SupervisorInheritanceTest {

    private final UUID workshopId = UUID.fromString("00000000-0000-7000-8000-000000000011");
    private final UUID departmentId = UUID.fromString("00000000-0000-7000-8000-000000000012");
    private final UUID supervisorPostId = UUID.fromString("00000000-0000-7000-8000-000000000013");
    private final UUID firstPersonId = UUID.fromString("00000000-0000-7000-8000-000000000014");
    private final UUID secondPersonId = UUID.fromString("00000000-0000-7000-8000-000000000015");
    private final UUID firstUserId = UUID.fromString("00000000-0000-7000-8000-000000000016");
    private final UUID secondUserId = UUID.fromString("00000000-0000-7000-8000-000000000017");

    @Test
    @DisplayName("AC-APV-008 分管领导岗位向上继承且岗位换人后新流程解析到新任人员")
    void inheritsSupervisorPostAndReadsCurrentHolderForEachResolution() {
        OrgQueryApi org = mock(OrgQueryApi.class);
        QualificationApi qualifications = mock(QualificationApi.class);
        UserQueryApi users = mock(UserQueryApi.class);
        PermissionApi permissions = mock(PermissionApi.class);
        when(org.unit(workshopId)).thenReturn(unit(workshopId, departmentId, "WORKSHOP"));
        when(org.unit(departmentId)).thenReturn(unit(departmentId, null, "DEPARTMENT"));
        when(org.supervisorPost(workshopId)).thenReturn(Optional.empty());
        when(org.supervisorPost(departmentId)).thenReturn(Optional.of(supervisorPostId));
        when(org.activePost(supervisorPostId)).thenReturn(true);
        when(org.personsWithPost(supervisorPostId))
                .thenReturn(List.of(person(firstPersonId)), List.of(person(secondPersonId)));
        when(users.userOfPerson(firstPersonId))
                .thenReturn(Optional.of(user(firstUserId, firstPersonId)));
        when(users.userOfPerson(secondPersonId))
                .thenReturn(Optional.of(user(secondUserId, secondPersonId)));

        ApproverResolver resolver =
                new ApproverResolver(
                        org,
                        qualifications,
                        users,
                        permissions,
                        Clock.fixed(Instant.parse("2026-09-29T00:00:00Z"), ZoneOffset.UTC));
        var strategy =
                new ObjectMapper()
                        .valueToTree(
                                List.of(
                                        Map.of(
                                                "type", "SUPERVISOR",
                                                "orgField", "ownerOrgId")));
        List<UserRef> first =
                resolver.resolve(
                                strategy,
                                new ObjectMapper().createArrayNode(),
                                true,
                                Map.of("ownerOrgId", workshopId.toString()),
                                null)
                        .users();
        List<UserRef> afterPostChange =
                resolver.resolve(
                                strategy,
                                new ObjectMapper().createArrayNode(),
                                true,
                                Map.of("ownerOrgId", workshopId.toString()),
                                null)
                        .users();

        assertThat(first).extracting(UserRef::id).containsExactly(firstUserId);
        assertThat(afterPostChange).extracting(UserRef::id).containsExactly(secondUserId);
    }

    private static OrgUnitRef unit(UUID id, UUID parentId, String type) {
        return new OrgUnitRef(
                id, parentId, "/root/", 1, id.toString(), "单位", type, "ACTIVE", 0, Set.of());
    }

    private PersonRef person(UUID id) {
        return new PersonRef(id, "人员", departmentId, "ACTIVE");
    }

    private UserRef user(UUID id, UUID personId) {
        return new UserRef(id, personId, departmentId, null, true);
    }
}
