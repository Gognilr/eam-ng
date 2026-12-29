package com.plant.eam.contractor.app;

import com.plant.eam.common.api.BizException;
import com.plant.eam.contractor.domain.GateRules;
import com.plant.eam.contractor.api.ContractorQualificationApi.Evidence;
import java.time.*;
import java.util.*;
import org.junit.jupiter.api.*;
import static org.assertj.core.api.Assertions.*;

class AC_CTR_003_GateTest {
    UUID a=UUID.randomUUID(), b=UUID.randomUUID();
    LocalDate today=LocalDate.of(2026,12,29);
    @Test @DisplayName("AC-CTR-003 目的地必须同一属地")
    void split(){
        assertThat(GateRules.owner(List.of(a,a))).isEqualTo(a);
        assertThatThrownBy(()->GateRules.owner(List.of(a,b))).isInstanceOf(BizException.class);
    }
    @Test @DisplayName("AC-CTR-004 技术服务不得缺陪同、不得成为施工作业人")
    void escort(){
        assertThatThrownBy(()->GateRules.escort("SERVICE",false,null)).isInstanceOf(BizException.class);
        assertThat(GateRules.worker("SERVICE",true)).isFalse();
        GateRules.escort("INSPECTION",false,a);
    }
    @Test @DisplayName("AC-CTR-005 摄录、重点、超天数必须加签")
    void leader(){
        assertThat(GateRules.leader(true,false,1,7)).isTrue();
        assertThat(GateRules.leader(false,true,1,7)).isTrue();
        assertThat(GateRules.leader(false,false,7,7)).isFalse();
        assertThat(GateRules.leader(false,false,8,7)).isTrue();
    }
    @Test @DisplayName("AC-CTR-012 过期、撤销、当轮缺证、暂停不可入场")
    void invalid(){
        var yes=new Evidence(true,false,true,Set.of("A"),Set.of("SERVICE:NOTICE"),2,today);
        assertThat(GateRules.qualified(yes,Set.of("A"),Set.of("SERVICE:NOTICE"))).isTrue();
        assertThat(GateRules.qualified(yes,Set.of("B"),Set.of("SERVICE:NOTICE"))).isFalse();
        assertThat(GateRules.qualified(yes,Set.of(),Set.of("CONSTRUCTION:TEAM"))).isFalse();
        assertThat(GateRules.qualified(new Evidence(true,true,true,Set.of(),Set.of("SERVICE:NOTICE"),2,today),
            Set.of(),Set.of("SERVICE:NOTICE"))).isFalse();
        assertThat(GateRules.current("VALID",today,today,today.plusDays(1))).isFalse();
        assertThat(GateRules.current("REVOKED",today,today,today)).isFalse();
    }
    @Test @DisplayName("AC-CTR-007 同人另一有效证仍有范围，撤销末证后才撤组")
    void union(){
        assertThat(GateRules.end(List.of(today,today.plusDays(1)))).contains(today.plusDays(1));
        assertThat(GateRules.end(List.of(today))).contains(today);
        assertThat(GateRules.end(List.of())).isEmpty();
    }
    @Test @DisplayName("AC-CTR-008 断开降级，恢复不允许继续手工核入")
    void fallback(){
        assertThat(GateRules.manual("ICC_API","DOWN")).isTrue();
        assertThat(GateRules.manual("ICC_API","OK")).isFalse();
        assertThat(GateRules.manual("NONE","OK")).isTrue();
    }
    @Test @DisplayName("AC-CTR-009 撤销未达及授权缺失均列差异")
    void diff(){
        assertThat(GateRules.differences(Map.of("A",today,"B",today),Map.of("B",today,"C",today)))
            .containsExactlyInAnyOrder("A","C");
    }
    @Test @DisplayName("AC-CTR-015 离线交换包只含最小名单及原号对应照片")
    void archive() throws Exception {
        byte[] bytes=GateReports.exchange(List.of(new GateReports.Exchange(a,"虚构人员","G1",today,new byte[]{1,2})));
        try(var input=new java.util.zip.ZipInputStream(new java.io.ByteArrayInputStream(bytes))){
            assertThat(input.getNextEntry().getName()).isEqualTo("persons.csv");
            assertThat(new String(input.readAllBytes(),java.nio.charset.StandardCharsets.UTF_8)).contains("G1",a.toString());
            assertThat(input.getNextEntry().getName()).isEqualTo("photos/"+a+".jpg");
            assertThat(input.readAllBytes()).containsExactly(1,2);
            assertThat(input.getNextEntry()).isNull();
        }
    }
    @Test @DisplayName("AC-CTR-013 清点按实际区域筛选并保留原人")
    void muster() throws Exception {
        var data=List.of(new GateForms.Occupant(a,"甲","虚构",b,"东区","RC-A",OffsetDateTime.now(),true));
        try(var book=new org.apache.poi.xssf.usermodel.XSSFWorkbook(new java.io.ByteArrayInputStream(GateReports.muster(data)))){
            assertThat(book.getSheetAt(0).getRow(1).getCell(0).getStringCellValue()).isEqualTo("东区");
            assertThat(book.getSheetAt(0).getRow(1).getCell(1).getStringCellValue()).isEqualTo("甲");
        }
    }
}
