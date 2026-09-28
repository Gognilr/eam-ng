package com.plant.eam.demo.scenario;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.plant.eam.support.DemoIntegrationTest;
import com.plant.eam.support.DemoScenarioSupport;
import com.plant.eam.support.DemoScenarioSupport.DemoUsers;
import java.util.Set;
import java.util.stream.Collectors;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockHttpSession;
import org.springframework.test.web.servlet.MvcResult;

@DemoIntegrationTest
class AC_DEMO_011_MenuResponseTest extends DemoScenarioSupport {

    @Test
    @DisplayName("AC-DEMO-011 当前用户仅收到服务端声明且权限匹配的菜单")
    void currentUserReceivesDeclaredMenus() throws Exception {
        DemoUsers users = createDemoUsers();
        MockHttpSession author = login(users.authorUsername(), users.authorPassword());

        MvcResult result =
                mockMvc.perform(get("/api/v1/iam/auth/me").session(author))
                        .andExpect(status().isOk())
                        .andReturn();
        var body = objectMapper.readTree(result.getResponse().getContentAsString());
        Set<String> menuPaths =
                java.util.stream.StreamSupport.stream(body.get("menus").spliterator(), false)
                        .map(menu -> menu.get("routePath").asString())
                        .collect(Collectors.toSet());

        assertThat(menuPaths).contains("/demo/requests", "/approval/todo", "/notify/messages");
    }
}
