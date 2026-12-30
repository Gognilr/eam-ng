package com.plant.eam.contractor.app;

import static org.assertj.core.api.Assertions.*;

import com.plant.eam.common.api.BizException;
import com.plant.eam.contractor.api.ContractorQualificationApi.Evidence;
import com.plant.eam.contractor.domain.GateRules;
import java.time.*;
import java.util.*;
import org.junit.jupiter.api.*;

public abstract class GateScenarioFixture {
    UUID a = UUID.randomUUID(), b = UUID.randomUUID();
    LocalDate today = LocalDate.of(2026, 12, 29);

    protected final void verifySplit() {
        assertThat(GateRules.owner(List.of(a, a))).isEqualTo(a);
        assertThatThrownBy(() -> GateRules.owner(List.of(a, b))).isInstanceOf(BizException.class);
    }

    protected final void verifyEscort() {
        assertThatThrownBy(() -> GateRules.escort("SERVICE", false, null))
                .isInstanceOf(BizException.class);
        assertThat(GateRules.worker("SERVICE", true)).isFalse();
        GateRules.escort("INSPECTION", false, a);
    }

    protected final void verifyLeader() {
        assertThat(GateRules.leader(true, false, 1, 7)).isTrue();
        assertThat(GateRules.leader(false, true, 1, 7)).isTrue();
        assertThat(GateRules.leader(false, false, 7, 7)).isFalse();
        assertThat(GateRules.leader(false, false, 8, 7)).isTrue();
    }

    protected final void verifyInvalid() {
        var yes = new Evidence(true, false, true, Set.of("A"), Set.of("SERVICE:NOTICE"), 2, today);
        assertThat(GateRules.qualified(yes, Set.of("A"), Set.of("SERVICE:NOTICE"))).isTrue();
        assertThat(GateRules.qualified(yes, Set.of("B"), Set.of("SERVICE:NOTICE"))).isFalse();
        assertThat(GateRules.qualified(yes, Set.of(), Set.of("CONSTRUCTION:TEAM"))).isFalse();
        assertThat(
                        GateRules.qualified(
                                new Evidence(
                                        true,
                                        true,
                                        true,
                                        Set.of(),
                                        Set.of("SERVICE:NOTICE"),
                                        2,
                                        today),
                                Set.of(),
                                Set.of("SERVICE:NOTICE")))
                .isFalse();
        assertThat(GateRules.current("VALID", today, today, today.plusDays(1))).isFalse();
        assertThat(GateRules.current("REVOKED", today, today, today)).isFalse();
    }

    protected final void verifyUnion() {
        assertThat(GateRules.end(List.of(today, today.plusDays(1)))).contains(today.plusDays(1));
        assertThat(GateRules.end(List.of(today))).contains(today);
        assertThat(GateRules.end(List.of())).isEmpty();
    }

    protected final void verifyFallback() {
        assertThat(GateRules.manual("ICC_API", "DOWN")).isTrue();
        assertThat(GateRules.manual("ICC_API", "OK")).isFalse();
        assertThat(GateRules.manual("NONE", "OK")).isTrue();
    }

    protected final void verifyDiff() {
        assertThat(
                        GateRules.differences(
                                Map.of("A", today, "B", today), Map.of("B", today, "C", today)))
                .containsExactlyInAnyOrder("A", "C");
    }

    protected final void verifyArchive() throws Exception {
        byte[] bytes =
                GateReports.exchange(
                        List.of(
                                new GateReports.Exchange(
                                        a, "虚构人员", "G1", today, new byte[] {1, 2})));
        try (var input =
                new java.util.zip.ZipInputStream(new java.io.ByteArrayInputStream(bytes))) {
            assertThat(input.getNextEntry().getName()).isEqualTo("persons.csv");
            assertThat(new String(input.readAllBytes(), java.nio.charset.StandardCharsets.UTF_8))
                    .contains("G1", a.toString());
            assertThat(input.getNextEntry().getName()).isEqualTo("photos/" + a + ".jpg");
            assertThat(input.readAllBytes()).containsExactly(1, 2);
            assertThat(input.getNextEntry()).isNull();
        }
    }

    protected final void verifyMuster() throws Exception {
        var data =
                List.of(
                        new GateForms.Occupant(
                                a, "甲", "虚构", b, "东区", "RC-A", OffsetDateTime.now(), true));
        try (var book =
                new org.apache.poi.xssf.usermodel.XSSFWorkbook(
                        new java.io.ByteArrayInputStream(GateReports.muster(data)))) {
            assertThat(book.getSheetAt(0).getRow(1).getCell(0).getStringCellValue())
                    .isEqualTo("东区");
            assertThat(book.getSheetAt(0).getRow(1).getCell(1).getStringCellValue()).isEqualTo("甲");
        }
    }
}
