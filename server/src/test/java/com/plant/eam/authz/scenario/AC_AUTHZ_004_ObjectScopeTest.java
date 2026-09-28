package com.plant.eam.authz.scenario;

import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.plant.eam.authz.support.AuthzScenarioSupport;
import com.plant.eam.support.DemoIntegrationTest;
import com.plant.eam.support.DemoScenarioSupport.DemoUsers;
import java.util.UUID;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockHttpSession;
import org.springframework.test.web.servlet.result.MockMvcResultMatchers;

@DemoIntegrationTest
@DisplayName("AC-AUTHZ-004 范围外编号读取统一返回 404")
class AC_AUTHZ_004_ObjectScopeTest extends AuthzScenarioSupport {

    @Test
    @DisplayName("范围外用户不能通过 URL 猜测单据编号")
    void requestOutsideCurrentOrganizationIsHidden() throws Exception {
        DemoUsers owner = createDemoUsers();
        MockHttpSession author = login(owner.authorUsername(), owner.authorPassword());
        UUID documentId = createRequest(owner, author);
        UUID fileId = uploadAndAttachPhoto(owner, author, documentId);
        DemoUsers outsider = createDemoUsers();
        MockHttpSession outsiderSession =
                login(outsider.authorUsername(), outsider.authorPassword());

        mockMvc.perform(get("/api/v1/demo/requests/{id}", documentId).session(outsiderSession))
                .andExpect(status().isNotFound())
                .andExpect(MockMvcResultMatchers.jsonPath("$.code").value("COMMON-404"));

        mockMvc.perform(get("/api/v1/file/files/{id}/content", fileId).session(outsiderSession))
                .andExpect(status().isNotFound())
                .andExpect(MockMvcResultMatchers.jsonPath("$.code").value("COMMON-404"));
    }
}
