package com.plant.eam.org.scenario;

import static org.hamcrest.Matchers.hasItem;
import static org.hamcrest.Matchers.not;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.plant.eam.org.support.OrgApiScenarioSupport;
import com.plant.eam.support.DemoIntegrationTest;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.JsonNode;

@DemoIntegrationTest
@DisplayName("AC-ORG-007 主岗日期重叠冲突")
class AC_ORG_007_PrimaryPostOverlapTest extends OrgApiScenarioSupport {

    @Test
    void overlappingPrimaryPostConflictsAndAppointmentsRemainScoped() throws Exception {
        OrgOperator operator = createOrgOperator();
        UUID newPostId = createPost(operator);
        LocalDate today = LocalDate.ofInstant(clock.instant(), ZoneId.of("Asia/Shanghai"));

        mockMvc.perform(
                        post("/api/v1/org/person-posts")
                                .session(operator.session())
                                .with(csrf())
                                .contentType("application/json")
                                .content(
                                        objectMapper.writeValueAsString(
                                                Map.of(
                                                        "personId",
                                                        operator.personId(),
                                                        "postId",
                                                        newPostId,
                                                        "primaryPost",
                                                        true,
                                                        "startDate",
                                                        today.toString()))))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("ORG-013"));

        var createdResult =
                mockMvc.perform(
                                post("/api/v1/org/person-posts")
                                        .session(operator.session())
                                        .with(csrf())
                                        .contentType("application/json")
                                        .content(
                                                objectMapper.writeValueAsString(
                                                        Map.of(
                                                                "personId",
                                                                operator.personId(),
                                                                "postId",
                                                                newPostId,
                                                                "primaryPost",
                                                                false,
                                                                "startDate",
                                                                today.toString()))))
                        .andExpect(status().isCreated())
                        .andReturn();
        JsonNode created = objectMapper.readTree(createdResult.getResponse().getContentAsString());
        UUID appointmentId = UUID.fromString(created.get("id").asText());
        mockMvc.perform(
                        get("/api/v1/org/person-posts")
                                .session(operator.session())
                                .param("personId", operator.personId().toString()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$[*].id", hasItem(appointmentId.toString())));

        UUID outOfScopePersonId =
                jdbcTemplate.queryForObject(
                        "select person_id from sys.iam_user where id = ?",
                        UUID.class,
                        operator.users().approverUserId());
        Appointment outOfScope =
                jdbcTemplate.queryForObject(
                        "select id, person_id, post_id, primary_post, start_date, end_date, version from sys.org_person_post where person_id = ?",
                        (rs, rowNum) ->
                                new Appointment(
                                        rs.getObject("id", UUID.class),
                                        rs.getObject("person_id", UUID.class),
                                        rs.getObject("post_id", UUID.class),
                                        rs.getBoolean("primary_post"),
                                        rs.getObject("start_date", LocalDate.class),
                                        rs.getObject("end_date", LocalDate.class),
                                        rs.getLong("version")),
                        outOfScopePersonId);
        mockMvc.perform(
                        put("/api/v1/org/person-posts/{id}", outOfScope.id())
                                .session(operator.session())
                                .with(csrf())
                                .contentType("application/json")
                                .content(
                                        objectMapper.writeValueAsString(
                                                Map.of(
                                                        "version", outOfScope.version(),
                                                        "personId", outOfScope.personId(),
                                                        "postId", outOfScope.postId(),
                                                        "primaryPost", outOfScope.primaryPost(),
                                                        "startDate",
                                                                outOfScope
                                                                        .startDate()
                                                                        .toString()))))
                .andExpect(status().isNotFound());
        mockMvc.perform(get("/api/v1/org/person-posts").session(operator.session()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$[*].id", not(hasItem(outOfScope.id().toString()))));
    }

    private UUID createPost(OrgOperator operator) throws Exception {
        String code = code();
        var result =
                mockMvc.perform(
                                post("/api/v1/org/posts")
                                        .session(operator.session())
                                        .with(csrf())
                                        .contentType("application/json")
                                        .content(
                                                objectMapper.writeValueAsString(
                                                        Map.of(
                                                                "code",
                                                                code,
                                                                "name",
                                                                "验收第二岗位",
                                                                "orgUnitId",
                                                                operator.orgUnitId(),
                                                                "sort",
                                                                0,
                                                                "enabled",
                                                                true))))
                        .andExpect(status().isCreated())
                        .andReturn();
        return UUID.fromString(
                objectMapper
                        .readTree(result.getResponse().getContentAsString())
                        .get("id")
                        .asText());
    }

    private record Appointment(
            UUID id,
            UUID personId,
            UUID postId,
            boolean primaryPost,
            LocalDate startDate,
            LocalDate endDate,
            long version) {}
}
