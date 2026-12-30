package com.plant.eam.pm.scenario;

import static com.plant.eam.pm.domain.MaintenanceRules.*;
import static org.assertj.core.api.Assertions.*;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.*;
import org.junit.jupiter.api.*;

class AC_PM_001_MaintenanceTest {
    final UUID pump = UUID.randomUUID();
    final LocalDate day = LocalDate.of(2026, 12, 29);

    @Test
    @DisplayName("AC-PM-001 同名覆盖仅替换同一台同一部位")
    void applies() {
        assertThat(overrides("轴承", "巡查", "轴承", "巡查")).isTrue();
        assertThat(overrides("轴承", "巡查", "齿轮", "巡查")).isFalse();
    }

    Job job(String point, int offset, String stop, boolean state) {
        return new Job(
                UUID.randomUUID(), pump, point, day.plusDays(offset), stop, state, false, "机修");
    }

    @Test
    @DisplayName("AC-PM-002 三项合单，窗口含边界且不传递，两部件独立")
    void merge() {
        var a = job("主轴", 0, null, false);
        var b = job("主轴", 6, null, false);
        var c = job("主轴", 7, null, false);
        var d = job("主轴", 8, null, false);
        var e = job("联轴器", 0, null, false);
        assertThat(groups(List.of(d, c, a, e, b), 7))
                .containsExactlyInAnyOrder(List.of(a, b, c), List.of(d), List.of(e));
    }

    @Test
    @DisplayName("AC-PM-003 停机只入池")
    void shutdown() {
        assertThat(groups(List.of(job("轴", 0, "UNIT", false)), 7)).isEmpty();
    }

    @Test
    @DisplayName("AC-PM-004 法定日期不得漂移")
    void statutory() {
        assertThat(changeAllowed(true, false, 1, 1, false)).isFalse();
    }

    @Test
    @DisplayName("AC-PM-005 异常不混入周期，报修重合待核")
    void alarm() {
        assertThat(groups(List.of(job("轴", 0, null, true), job("轴", 0, null, false)), 7))
                .hasSize(2);
        assertThat(destination(true, true, null)).isEqualTo("REVIEW");
        assertThat(destination(true, false, null)).isEqualTo("READY");
    }

    @Test
    @DisplayName("AC-PM-006 停用暂停，启用和备用才恢复")
    void pause() {
        assertThat(runnable("SEALED")).isFalse();
        assertThat(runnable("PENDING_SCRAP")).isFalse();
        assertThat(runnable("RUNNING") && runnable("STANDBY")).isTrue();
    }

    @Test
    @DisplayName("AC-PM-007 V09 拒绝合单部分延期、已执行和状态触发")
    void delay() {
        assertThat(changeAllowed(false, false, 3, 1, false)).isFalse();
        assertThat(changeAllowed(false, false, 3, 3, true)).isFalse();
        assertThat(changeAllowed(false, true, 1, 1, false)).isFalse();
        assertThat(changeAllowed(false, false, 3, 3, false)).isTrue();
    }

    @Test
    @DisplayName("AC-PM-008 旧版步骤保持原顺序和内容")
    void freeze() {
        var steps = new ArrayList<>(List.of("量隙", "试转"));
        var copy = frozen(steps);
        steps.clear();
        assertThat(copy).containsExactly("量隙", "试转");
        assertThatThrownBy(() -> copy.add("更换")).isInstanceOf(UnsupportedOperationException.class);
    }

    @Test
    @DisplayName("AC-PM-009 同日主备、在修设备去重、负荷超限")
    void overlap() {
        var other = UUID.randomUUID();
        assertThat(parallel(List.of(pump, pump), 1)).isFalse();
        assertThat(parallel(List.of(pump, other), 1)).isTrue();
        assertThat(overload(List.of(BigDecimal.TEN, BigDecimal.ONE), BigDecimal.TEN)).isTrue();
    }

    @Test
    @DisplayName("AC-PM-010 下达后不能直接编辑或跨版本变更")
    void changes() {
        assertThat(editable("RELEASED", 3, 3, false)).isFalse();
        assertThat(editable("RELEASED", 3, 2, true)).isFalse();
        assertThat(editable("RELEASED", 3, 3, true)).isTrue();
    }

    @Test
    @DisplayName("AC-PM-011 需求按存货和单位分开，不把未知在途当零")
    void stock() {
        assertThat(total(List.of(new BigDecimal("2.1"), BigDecimal.TEN)))
                .isEqualByComparingTo("12.1");
        assertThat(shortageStatus()).isEqualTo("待核");
    }

    @Test
    @DisplayName("AC-PM-012 换补油分开，标签不符或换机不得办理")
    void nfc() {
        assertThat(oilType(true)).isNotEqualTo(oilType(false));
        assertThat(matches("AABB", "aabb", pump, pump)).isTrue();
        assertThat(matches("AABB", "BBCC", pump, pump)).isFalse();
        assertThat(matches("AABB", "AABB", pump, UUID.randomUUID())).isFalse();
    }

    @Test
    @DisplayName("AC-PM-013 仅原工单关闭可完成待办")
    void close() {
        assertThat(completes(pump, pump, "CLOSED")).isTrue();
        assertThat(completes(pump, UUID.randomUUID(), "CLOSED")).isFalse();
        assertThat(completes(pump, pump, "REJECTED")).isFalse();
    }
}
