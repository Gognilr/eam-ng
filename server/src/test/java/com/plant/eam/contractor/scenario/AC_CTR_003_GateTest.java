package com.plant.eam.contractor.scenario;

import com.plant.eam.contractor.app.GateScenarioFixture;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

class AC_CTR_003_GateTest extends GateScenarioFixture {
    @Test
    @DisplayName("AC-CTR-003 目的地必须同一属地")
    void split() {
        verifySplit();
    }

    @Test
    @DisplayName("AC-CTR-004 技术服务不得缺陪同、不得成为施工作业人")
    void escort() {
        verifyEscort();
    }

    @Test
    @DisplayName("AC-CTR-005 摄录、重点、超天数必须加签")
    void leader() {
        verifyLeader();
    }

    @Test
    @DisplayName("AC-CTR-012 过期、撤销、当轮缺证、暂停不可入场")
    void invalid() {
        verifyInvalid();
    }

    @Test
    @DisplayName("AC-CTR-007 同人另一有效证仍有范围，撤销末证后才撤组")
    void union() {
        verifyUnion();
    }

    @Test
    @DisplayName("AC-CTR-008 断开降级，恢复不允许继续手工核入")
    void fallback() {
        verifyFallback();
    }

    @Test
    @DisplayName("AC-CTR-009 撤销未达及授权缺失均列差异")
    void diff() {
        verifyDiff();
    }

    @Test
    @DisplayName("AC-CTR-015 离线交换包只含最小名单及原号对应照片")
    void archive() throws Exception {
        verifyArchive();
    }

    @Test
    @DisplayName("AC-CTR-013 清点按实际区域筛选并保留原人")
    void muster() throws Exception {
        verifyMuster();
    }
}
