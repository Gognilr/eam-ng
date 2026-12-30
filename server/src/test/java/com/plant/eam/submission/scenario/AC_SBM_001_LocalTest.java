package com.plant.eam.submission.scenario;

import static org.junit.jupiter.api.Assertions.*;

import com.plant.eam.submission.domain.Envelope;
import com.plant.eam.submission.domain.Envelope.Field;
import java.time.*;
import java.util.*;
import org.junit.jupiter.api.*;

class AC_SBM_001_LocalTest {

    @Test
    @DisplayName("AC-SBM-001 本地映射，编码与常量转换")
    void preview() {
        var fields =
                List.of(
                        new Field(
                                "level",
                                List.of("levelCode"),
                                null,
                                Map.of("MAJOR", "4"),
                                null,
                                null),
                        new Field("code", List.of(), "TEST", Map.of(), null, null));
        assertEquals(
                Map.of("level", "4", "code", "TEST"),
                Envelope.map(fields, Map.of("levelCode", "MAJOR")));
    }

    @Test
    @DisplayName("AC-SBM-002 重大确认事件仅触发本人授权配置")
    void event() {
        assertTrue(Envelope.trigger("EVENT", "EVENT", true, true));
        assertFalse(Envelope.trigger("MANUAL", "EVENT", true, true));
    }

    @Test
    @DisplayName("AC-SBM-003 失败重试到限后保留待处理，恢复后回执")
    void retry() {
        assertEquals("FAILED", Envelope.outcome(false, 1, 2));
        assertEquals("HOLD", Envelope.outcome(false, 2, 2));
        assertEquals("ACKED", Envelope.outcome(true, 3, 2));
    }

    @Test
    @DisplayName("AC-SBM-004 按上次成功摘要判重，整改后更新")
    void changed() {
        assertEquals("UPDATE", Envelope.action("old", "new"));
        assertEquals("SKIP", Envelope.action("old", "old"));
        assertEquals("CREATE", Envelope.action(null, "new"));
    }

    @Test
    @DisplayName("AC-SBM-005 模块和通道停用不推进水位")
    void disabled() {
        assertFalse(Envelope.trigger("SCHEDULE", "SCHEDULE", false, true));
        assertFalse(Envelope.trigger("SCHEDULE", "SCHEDULE", true, false));
        assertTrue(Envelope.trigger("SCHEDULE", "SCHEDULE", true, true));
    }

    @Test
    @DisplayName("AC-SBM-006 任意脚本和非白名单字段拒绝")
    void invalid() {
        for (String key : List.of("docNo()", "identity", "script", "source.levelCode"))
            assertThrows(
                    RuntimeException.class,
                    () ->
                            Envelope.validate(
                                    List.of(
                                            new Field(
                                                    "code",
                                                    List.of(key),
                                                    null,
                                                    Map.of(),
                                                    null,
                                                    null))));
    }
}
