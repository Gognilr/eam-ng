package com.plant.eam.demo.scenario;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.plant.eam.support.DemoIntegrationTest;
import com.plant.eam.support.DemoScenarioSupport;
import com.plant.eam.support.DemoScenarioSupport.DemoUsers;
import jakarta.servlet.http.Cookie;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.http.MediaType;
import org.springframework.mock.web.MockHttpSession;
import org.springframework.test.web.servlet.MvcResult;

@DemoIntegrationTest
class AC_DEMO_012_CsrfBootstrapTest extends DemoScenarioSupport {

    @Test
    @DisplayName("AC-DEMO-012 首登前引导 CSRF token，认证和退出后刷新 token")
    void csrfBootstrapProtectsLoginAndRefreshesAfterAuthenticationAndLogout() throws Exception {
        DemoUsers users = createDemoUsers();
        String loginBody =
                objectMapper.writeValueAsString(
                        java.util.Map.of(
                                "username", users.authorUsername(),
                                "password", users.authorPassword()));

        MvcResult initialToken =
                mockMvc.perform(get("/api/v1/iam/auth/csrf"))
                        .andExpect(status().isOk())
                        .andExpect(jsonPath("$.headerName").value("X-XSRF-TOKEN"))
                        .andExpect(jsonPath("$.token").isNotEmpty())
                        .andReturn();
        assertThat(csrfSetCookie(initialToken)).doesNotContain("HttpOnly");
        Cookie initialCookie = csrfCookie(initialToken);
        assertResponseTokenMatchesCookie(initialToken, initialCookie);

        MvcResult missingHeader =
                mockMvc.perform(
                                post("/api/v1/iam/auth/login")
                                        .cookie(initialCookie)
                                        .contentType(MediaType.APPLICATION_JSON)
                                        .content(loginBody))
                        .andReturn();
        assertThat(missingHeader.getResponse().getStatus()).isEqualTo(403);

        MvcResult mismatch =
                mockMvc.perform(
                                post("/api/v1/iam/auth/login")
                                        .cookie(initialCookie)
                                        .header("X-XSRF-TOKEN", "invalid-token")
                                        .contentType(MediaType.APPLICATION_JSON)
                                        .content(loginBody))
                        .andReturn();
        assertThat(mismatch.getResponse().getStatus()).isEqualTo(403);

        MvcResult login =
                mockMvc.perform(
                                post("/api/v1/iam/auth/login")
                                        .cookie(initialCookie)
                                        .header("X-XSRF-TOKEN", initialCookie.getValue())
                                        .contentType(MediaType.APPLICATION_JSON)
                                        .content(loginBody))
                        .andReturn();
        assertThat(login.getResponse().getStatus())
                .as(login.getResponse().getContentAsString())
                .isEqualTo(200);
        MockHttpSession session = (MockHttpSession) login.getRequest().getSession(false);
        assertThat(session).isNotNull();
        assertThat(login.getResponse().getHeaders("Set-Cookie"))
                .anySatisfy(value -> assertThat(value).contains("XSRF-TOKEN=;"));

        MvcResult authenticatedToken =
                mockMvc.perform(get("/api/v1/iam/auth/csrf").session(session))
                        .andExpect(status().isOk())
                        .andReturn();
        Cookie authenticatedCookie = csrfCookie(authenticatedToken);
        assertResponseTokenMatchesCookie(authenticatedToken, authenticatedCookie);
        assertThat(authenticatedCookie.getValue()).isNotEqualTo(initialCookie.getValue());

        mockMvc.perform(
                        post("/api/v1/iam/auth/logout")
                                .session(session)
                                .cookie(authenticatedCookie))
                .andExpect(status().isForbidden());

        MvcResult logout =
                mockMvc.perform(
                                post("/api/v1/iam/auth/logout")
                                        .session(session)
                                        .cookie(authenticatedCookie)
                                        .header("X-XSRF-TOKEN", authenticatedCookie.getValue()))
                        .andExpect(status().isNoContent())
                        .andReturn();
        assertThat(logout.getResponse().getHeaders("Set-Cookie"))
                .anySatisfy(value -> assertThat(value).contains("XSRF-TOKEN=;"));

        MvcResult postLogoutToken =
                mockMvc.perform(get("/api/v1/iam/auth/csrf"))
                        .andExpect(status().isOk())
                        .andExpect(jsonPath("$.token").isNotEmpty())
                        .andReturn();
        Cookie finalCookie = csrfCookie(postLogoutToken);
        assertResponseTokenMatchesCookie(postLogoutToken, finalCookie);
        assertThat(finalCookie.getValue()).isNotEqualTo(authenticatedCookie.getValue());
    }

    private void assertResponseTokenMatchesCookie(MvcResult response, Cookie cookie)
            throws Exception {
        String responseToken =
                objectMapper
                        .readTree(response.getResponse().getContentAsString())
                        .get("token")
                        .asString();
        assertThat(responseToken).isEqualTo(cookie.getValue());
    }

    private static Cookie csrfCookie(MvcResult result) {
        String value = csrfSetCookie(result).split(";", 2)[0].substring("XSRF-TOKEN=".length());
        return new Cookie("XSRF-TOKEN", value);
    }

    private static String csrfSetCookie(MvcResult result) {
        return result.getResponse().getHeaders("Set-Cookie").stream()
                .filter(value -> value.startsWith("XSRF-TOKEN="))
                .reduce((first, last) -> last)
                .orElseThrow(() -> new AssertionError("响应未设置 XSRF-TOKEN Cookie"));
    }
}
