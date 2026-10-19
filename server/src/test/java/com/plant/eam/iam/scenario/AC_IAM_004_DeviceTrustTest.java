package com.plant.eam.iam.scenario;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.plant.eam.org.api.OrgQueryApi;
import com.plant.eam.org.api.PersonSyncRef;
import com.plant.eam.support.DemoIntegrationTest;
import com.plant.eam.support.PostgresTestSupport;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.web.servlet.MockMvc;

@DemoIntegrationTest
@TestPropertySource(properties = "eam.security.trusted-proxies=127.0.0.1")
@DisplayName("AC-IAM-004 终端注册和证书身份必须经过可信入口")
class AC_IAM_004_DeviceTrustTest extends PostgresTestSupport {

    @Autowired private MockMvc mockMvc;

    @Autowired private OrgQueryApi organizations;

    @Autowired private JdbcTemplate jdbc;

    @Test
    @DisplayName("没有受信内网入口时，终端注册即使携带注册码也被拒绝")
    void enrollmentFailsClosedWithoutTrustedIngress() throws Exception {
        mockMvc.perform(
                        post("/mapi/v1/iam/devices/enroll")
                                .with(
                                        request -> {
                                            request.setRemoteAddr("192.0.2.45");
                                            return request;
                                        })
                                .contentType("application/json")
                                .content("{\"enrollCode\":\"untrusted\",\"csrPem\":\"untrusted\"}"))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value("IAM-007"));
    }

    @Test
    @DisplayName("不能从非受信代理提交客户端证书指纹头取得移动身份")
    void clientSuppliedFingerprintFromUntrustedPeerIsRejected() throws Exception {
        mockMvc.perform(
                        post("/mapi/v1/sync/push")
                                .with(
                                        request -> {
                                            request.setRemoteAddr("192.0.2.46");
                                            return request;
                                        })
                                .header("X-Client-Cert-Fingerprint", "a".repeat(64))
                                .contentType("application/json")
                                .content("{\"ops\":[]}"))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value("IAM-007"));
    }

    @Test
    @DisplayName("离线凭据人员查询只返回终端组织树内的有效人员")
    void activePersonQueryIsBoundToTerminalOrgTree() {
        String typeCode = "T" + UUID.randomUUID().toString().replace("-", "").substring(0, 10);
        jdbc.update(
                "insert into sys.org_type (id, code, name) values (?, ?, ?)",
                UUID.randomUUID(),
                typeCode,
                typeCode);
        UUID root = insertUnit(null, null, 1, typeCode);
        UUID child = insertUnit(root, "/" + root + "/", 2, typeCode);
        UUID outside = insertUnit(null, null, 1, typeCode);
        UUID rootPerson = insertPerson(root, "ACTIVE");
        UUID childPerson = insertPerson(child, "ACTIVE");
        insertPerson(child, "LEFT");
        insertPerson(outside, "ACTIVE");

        List<PersonSyncRef> scoped = organizations.activePersonsInTree(root);

        assertThat(scoped)
                .extracting(PersonSyncRef::id)
                .containsExactlyInAnyOrder(rootPerson, childPerson);
    }

    @Test
    @DisplayName("受信入口提交已停用终端证书时返回 IAM-009，即使证书已撤销")
    void disabledTerminalIsDistinguishedFromUnknownCertificate() throws Exception {
        String typeCode = "T" + UUID.randomUUID().toString().replace("-", "").substring(0, 10);
        jdbc.update(
                "insert into sys.org_type (id, code, name) values (?, ?, ?)",
                UUID.randomUUID(),
                typeCode,
                typeCode);
        UUID ownerOrgId = insertUnit(null, null, 1, typeCode);
        UUID deviceId = UUID.randomUUID();
        String fingerprint = "ab".repeat(32);
        jdbc.update(
                "insert into sys.iam_device (id, device_no, name, device_kind, mode, owner_org_id, status) values (?, ?, ?, 'EX_PAD', 'SHARED', ?, 'DISABLED')",
                deviceId,
                "TERM-" + deviceId.toString().substring(0, 8),
                "停用终端",
                ownerOrgId);
        jdbc.update(
                "insert into sys.iam_device_cert (device_id, serial_no, fingerprint, subject, not_before, not_after, status, revoked_at, revoke_reason) values (?, ?, ?, ?, current_timestamp - interval '1 day', current_timestamp + interval '1 day', 'REVOKED', current_timestamp, 'DEVICE_DISABLED')",
                deviceId,
                "serial-" + deviceId,
                fingerprint,
                "CN=disabled-terminal");

        mockMvc.perform(
                        post("/mapi/v1/sync/pull")
                                .with(
                                        request -> {
                                            request.setRemoteAddr("127.0.0.1");
                                            return request;
                                        })
                                .header("X-Client-Cert-Fingerprint", fingerprint)
                                .contentType("application/json")
                                .content("{\"appVersion\":\"1.0.0\"}"))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value("IAM-009"));
    }

    private UUID insertUnit(UUID parent, String parentPath, int depth, String typeCode) {
        UUID id = UUID.randomUUID();
        String path = parentPath == null ? "/" + id + "/" : parentPath + id + "/";
        String unitCode = "U" + UUID.randomUUID().toString().replace("-", "").substring(0, 10);
        jdbc.update(
                "insert into sys.org_unit (id, parent_id, path, depth, code, name, type_code, status) values (?, ?, ?, ?, ?, ?, ?, 'ACTIVE')",
                id,
                parent,
                path,
                depth,
                unitCode,
                unitCode,
                typeCode);
        return id;
    }

    private UUID insertPerson(UUID unitId, String status) {
        UUID id = UUID.randomUUID();
        String employeeNo = "E" + UUID.randomUUID().toString().replace("-", "").substring(0, 12);
        jdbc.update(
                "insert into sys.org_person (id, emp_no, name, person_type, org_unit_id, status, left_date) values (?, ?, ?, 'EMPLOYEE', ?, ?, case when ? = 'LEFT' then current_date else null end)",
                id,
                employeeNo,
                employeeNo,
                unitId,
                status,
                status);
        return id;
    }
}
