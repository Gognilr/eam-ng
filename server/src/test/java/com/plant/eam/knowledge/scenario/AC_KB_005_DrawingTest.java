package com.plant.eam.knowledge.scenario;

import java.util.*;
import java.math.BigDecimal;
import java.time.*;
import org.junit.jupiter.api.*;
import static org.junit.jupiter.api.Assertions.*;
import com.plant.eam.knowledge.domain.DrawingPolicy;

class AC_KB_005_DrawingTest {

    @Test @DisplayName("AC-KB-005 已生效图换版保留历史，未审批版不入检索")
    void versions(){
        assertTrue(DrawingPolicy.visible("SUPERSEDED",true,false));
        assertFalse(DrawingPolicy.visible("SUPERSEDED",false,false));
        assertFalse(DrawingPolicy.visible("PENDING_REVIEW",true,false));
        assertTrue(DrawingPolicy.visible("EFFECTIVE",false,false));
    }
    @Test @DisplayName("AC-KB-006 仅有原图时不可声称转换成功")
    void missing(){
        assertEquals("请上传 PDF 版本",DrawingPolicy.preview(null));
        assertTrue(DrawingPolicy.preview(UUID.randomUUID()).contains("人工"));
    }
}
