package com.plant.eam.pm.scenario;

import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.*;

import com.plant.eam.asset.api.*;
import com.plant.eam.common.api.BizException;
import com.plant.eam.iam.api.*;
import com.plant.eam.inspection.api.MaintenanceInspectionApi;
import com.plant.eam.org.api.OrgQueryApi;
import com.plant.eam.pm.api.PmModel.*;
import com.plant.eam.pm.app.*;
import com.plant.eam.pm.app.PmStore.*;
import com.plant.eam.schedule.api.ScheduleApi;
import java.math.BigDecimal;
import java.time.*;
import java.util.*;
import org.junit.jupiter.api.*;

class AC_PM_012_LubricationTest {
    @Test
    @DisplayName("AC-PM-012 错签、换机、撤岗、版本冲突均不写实耗，正确标签只完成换油日程")
    void record() {
        var store = mock(PmStore.class);
        var nfc = mock(TerminalCapabilityApi.class);
        var mobile = mock(MobileIdentityApi.class);
        var org = mock(OrgQueryApi.class);
        var points = mock(MaintenanceInspectionApi.class);
        var assets = mock(AssetReferenceLockApi.class);
        var calendar = mock(ScheduleApi.class);
        var db = mock(org.springframework.jdbc.core.JdbcTemplate.class);
        var service =
                new Lubrication(store, db, null, points, assets, org, mobile, nfc, calendar, null);
        var me = UUID.randomUUID();
        var person = UUID.randomUUID();
        var post = UUID.randomUUID();
        var unit = UUID.randomUUID();
        var device = UUID.randomUUID();
        var asset = UUID.randomUUID();
        var tag = UUID.randomUUID();
        var scheduled = UUID.randomUUID();
        var checkpoint = UUID.randomUUID();
        var task = UUID.randomUUID();
        var oil = UUID.randomUUID();
        var op = UUID.randomUUID();
        var at = OffsetDateTime.parse("2026-12-29T16:00:00+08:00");
        var day = at.toLocalDate();
        var owner = new Owner(unit, null, null, asset, null);
        var user =
                new CurrentUser(
                        me,
                        "虚构本人",
                        person,
                        unit,
                        false,
                        List.of(),
                        List.of(),
                        device,
                        "CARD_PIN",
                        "EX_PAD",
                        "SHARED");
        when(store.user()).thenReturn(user);
        when(store.now()).thenReturn(at);
        when(store.today()).thenReturn(day);
        when(nfc.lockNfc()).thenReturn(true);
        var terminal =
                new MobileIdentityApi.MobileTerminal(
                        device, "测试", "EX_PAD", "SHARED", unit, null, "ACTIVE");
        when(mobile.currentTerminal())
                .thenReturn(
                        new MobileIdentityApi.MobileTerminal(
                                UUID.randomUUID(), "异机", "EX_PAD", "SHARED", unit, null, "ACTIVE"),
                        terminal);
        var due =
                new Due(
                        scheduled,
                        null,
                        UUID.randomUUID(),
                        "LUBE_CHANGE",
                        "前轴",
                        null,
                        post,
                        false,
                        0,
                        null,
                        null,
                        null);
        var current =
                new Row(
                        "DUE",
                        task,
                        1,
                        me,
                        owner,
                        checkpoint,
                        "测试",
                        "换油",
                        "OPEN",
                        "{}",
                        day,
                        null,
                        day,
                        null,
                        null,
                        null,
                        at.minusDays(1));
        when(store.get("DUE", task, true)).thenReturn(current);
        when(store.body(current, Due.class)).thenReturn(due);
        var point =
                new Row(
                        "POINT",
                        checkpoint,
                        1,
                        me,
                        owner,
                        oil,
                        "测试",
                        "前轴",
                        "ACTIVE",
                        "{}",
                        day,
                        null,
                        null,
                        null,
                        null,
                        null,
                        at);
        when(store.get("POINT", checkpoint, false)).thenReturn(point);
        var spec =
                new Point(
                        asset,
                        "前轴",
                        tag,
                        oil,
                        BigDecimal.ONE,
                        7,
                        day,
                        BigDecimal.TEN,
                        30,
                        day,
                        null,
                        post);
        when(store.body(point, LubeSpecification.class))
                .thenReturn(
                        new LubeSpecification(
                                spec,
                                new Oil("示例", "GEAR", "演示", "升"),
                                2,
                                UUID.randomUUID(),
                                due.rule()));
        var equipment = mock(EquipmentRef.class);
        when(equipment.ownerOrgId()).thenReturn(unit);
        when(equipment.id()).thenReturn(asset);
        when(equipment.useStatus()).thenReturn("RUNNING");
        when(assets.lockEquipment(asset)).thenReturn(equipment);
        when(org.activePost(post)).thenReturn(false, true);
        when(org.currentPostIds(person)).thenReturn(List.of(post));
        var valid = new LubeInput(op, 1, oil, BigDecimal.ONE, "AABB", at, null, null, List.of());
        when(points.verify(tag, 2, unit, "AABB", at)).thenReturn(true);
        assertThatThrownBy(() -> service.record(task, valid)).isInstanceOf(BizException.class);
        assertThatThrownBy(() -> service.record(task, valid)).isInstanceOf(BizException.class);
        assertThatThrownBy(
                        () ->
                                service.record(
                                        task,
                                        new LubeInput(
                                                op,
                                                1,
                                                oil,
                                                BigDecimal.ONE,
                                                "BBCC",
                                                at,
                                                null,
                                                null,
                                                List.of())))
                .isInstanceOf(BizException.class);
        assertThatThrownBy(
                        () ->
                                service.record(
                                        task,
                                        new LubeInput(
                                                op,
                                                0,
                                                oil,
                                                BigDecimal.ONE,
                                                "AABB",
                                                at,
                                                null,
                                                null,
                                                List.of())))
                .isInstanceOf(BizException.class);
        verifyNoInteractions(calendar, db);
        when(store.add(
                        eq("RECORD"),
                        eq(owner),
                        eq(task),
                        eq(task.toString()),
                        eq("换油"),
                        eq("DONE"),
                        any(OilUse.class),
                        eq(day),
                        isNull(),
                        isNull(),
                        eq(me)))
                .thenReturn(point);
        var receipt = service.record(task, valid);
        assertThat(receipt.task()).isEqualTo(task);
        assertThat(receipt.opId()).isEqualTo(op);
        verify(calendar).markDone(scheduled, at, null);
        verifyNoMoreInteractions(calendar);
        verify(store).move(current, "DONE", null, point.id(), me, "record");
    }
}
