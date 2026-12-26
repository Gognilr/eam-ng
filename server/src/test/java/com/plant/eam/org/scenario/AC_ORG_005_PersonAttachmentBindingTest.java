package com.plant.eam.org.scenario;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.plant.eam.org.support.OrgApiScenarioSupport;
import com.plant.eam.support.DemoIntegrationTest;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.JsonNode;

@DemoIntegrationTest
@DisplayName("AC-ORG-005 人员照片与签名样本绑定")
class AC_ORG_005_PersonAttachmentBindingTest extends OrgApiScenarioSupport {

    @Test
    void personFilesMustBeUploadedByActorAndReplacementSoftRemovesOldReferences() throws Exception {
        OrgOperator operator = createOrgOperator();
        UUID photo = upload("PHOTO", operator.session());
        UUID signature = upload("SIGNATURE", operator.session());

        JsonNode created = createPerson(operator, code(), "附件人员", photo, signature);
        UUID personId = UUID.fromString(created.get("id").asText());
        assertEquals(photo.toString(), created.get("photoFileId").asText());
        assertEquals(signature.toString(), created.get("signatureSampleFileId").asText());
        assertEquals("ACTIVE", fileStatus(photo));
        assertEquals("ACTIVE", fileStatus(signature));
        assertTrue(hasLiveReference(personId, photo, "PHOTO"));
        assertTrue(hasLiveReference(personId, signature, "SIGNATURE"));

        UUID replacementPhoto = upload("PHOTO", operator.session());
        mockMvc.perform(
                        put("/api/v1/org/persons/{id}", personId)
                                .session(operator.session())
                                .with(csrf())
                                .contentType("application/json")
                                .content(
                                        objectMapper.writeValueAsString(
                                                Map.of(
                                                        "version", created.get("version").asLong(),
                                                        "empNo", created.get("empNo").asText(),
                                                        "name", created.get("name").asText(),
                                                        "personType", "EMPLOYEE",
                                                        "orgUnitId", operator.orgUnitId(),
                                                        "specialtyCodes", List.of(),
                                                        "photoFileId", replacementPhoto))))
                .andExpect(status().isOk());

        assertTrue(hasLiveReference(personId, replacementPhoto, "PHOTO"));
        assertFalse(hasLiveReference(personId, photo, "PHOTO"));
        assertFalse(hasLiveReference(personId, signature, "SIGNATURE"));
        assertTrue(hasRemovedReference(personId, photo, "PHOTO"));
        assertTrue(hasRemovedReference(personId, signature, "SIGNATURE"));
        for (UUID old : List.of(photo, signature)) {
            assertEquals("ACTIVE", fileStatus(old));
            for (String part : List.of("content", "thumbnail")) {
                mockMvc.perform(
                                org.springframework.test.web.servlet.request.MockMvcRequestBuilders
                                        .get("/api/v1/file/files/{id}/" + part, old)
                                        .session(operator.session()))
                        .andExpect(status().isNotFound());
            }
            mockMvc.perform(
                            org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get(
                                            "/api/v1/file/files/{id}/content", old)
                                    .header("Range", "bytes=0-9")
                                    .session(operator.session()))
                    .andExpect(status().isNotFound());
        }
        mockMvc.perform(
                        org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get(
                                        "/api/v1/file/files/{id}/content", replacementPhoto)
                                .session(operator.session()))
                .andExpect(status().isOk());
        assertEquals(
                replacementPhoto,
                jdbcTemplate.queryForObject(
                        "select photo_file_id from sys.org_person where id = ?",
                        UUID.class,
                        personId));
        org.junit.jupiter.api.Assertions.assertNull(
                jdbcTemplate.queryForObject(
                        "select signature_sample_file_id from sys.org_person where id = ?",
                        UUID.class,
                        personId));
    }

    private JsonNode createPerson(
            OrgOperator operator, String empNo, String name, UUID photo, UUID signature)
            throws Exception {
        var result =
                mockMvc.perform(
                                post("/api/v1/org/persons")
                                        .session(operator.session())
                                        .with(csrf())
                                        .contentType("application/json")
                                        .content(
                                                objectMapper.writeValueAsString(
                                                        Map.of(
                                                                "empNo", empNo,
                                                                "name", name,
                                                                "personType", "EMPLOYEE",
                                                                "orgUnitId", operator.orgUnitId(),
                                                                "specialtyCodes", List.of(),
                                                                "photoFileId", photo,
                                                                "signatureSampleFileId",
                                                                        signature))))
                        .andExpect(status().isCreated())
                        .andReturn();
        return objectMapper.readTree(result.getResponse().getContentAsString());
    }

    private String fileStatus(UUID fileId) {
        return jdbcTemplate.queryForObject(
                "select status from sys.file_object where id = ?", String.class, fileId);
    }

    private boolean hasLiveReference(UUID personId, UUID fileId, String category) {
        Boolean found =
                jdbcTemplate.queryForObject(
                        "select exists (select 1 from sys.file_ref where doc_type = 'ORG_PERSON' and doc_id = ? and file_id = ? and category = ? and removed = false)",
                        Boolean.class,
                        personId,
                        fileId,
                        category);
        return Boolean.TRUE.equals(found);
    }

    private boolean hasRemovedReference(UUID personId, UUID fileId, String category) {
        Boolean found =
                jdbcTemplate.queryForObject(
                        "select exists (select 1 from sys.file_ref where doc_type = 'ORG_PERSON' and doc_id = ? and file_id = ? and category = ? and removed = true)",
                        Boolean.class,
                        personId,
                        fileId,
                        category);
        return Boolean.TRUE.equals(found);
    }
}
