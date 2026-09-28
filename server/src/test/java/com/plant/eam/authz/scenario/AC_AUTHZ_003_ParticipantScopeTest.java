package com.plant.eam.authz.scenario;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.plant.eam.authz.api.UserScopeApi;
import com.plant.eam.authz.support.AuthzScenarioSupport;
import com.plant.eam.support.DemoIntegrationTest;
import com.plant.eam.support.DemoScenarioSupport.DemoUsers;
import java.util.UUID;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.mock.web.MockHttpSession;

@DemoIntegrationTest
@DisplayName("AC-AUTHZ-003 单据参与人获得只读数据范围")
class AC_AUTHZ_003_ParticipantScopeTest extends AuthzScenarioSupport {

    @Autowired private UserScopeApi userScopeApi;

    @Test
    @DisplayName("审批参与人的编号由 authz API 纳入列表范围")
    void approverReceivesAssignedDocumentIdsWithoutReadingAuthzTables() throws Exception {
        DemoUsers users = createDemoUsers();
        MockHttpSession author = login(users.authorUsername(), users.authorPassword());
        UUID documentId = createRequest(users, author);
        submit(author, documentId);

        var filter = userScopeApi.scopeOf(users.approverUserId(), "DEMO_REQ", false);

        assertThat(filter.participantDocIds()).contains(documentId);
        assertThat(filter.includesDocument(documentId, null, false)).isTrue();
        assertThat(filter.includesDocument(documentId, null, true)).isFalse();

        MockHttpSession approver = login(users.approverUsername(), users.approverPassword());
        mockMvc.perform(get("/api/v1/demo/requests/{id}", documentId).session(approver))
                .andExpect(status().isOk());
    }
}
