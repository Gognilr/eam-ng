package com.plant.eam.maint.scenario;

import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

import com.plant.eam.maint.spi.WorkFactSource.Kind;
import com.plant.eam.maint.support.WorkEvidenceFixture;
import com.plant.eam.support.DemoIntegrationTest;
import java.util.*;
import org.junit.jupiter.api.*;

@DemoIntegrationTest
@DisplayName("AC-MAINT-016 完工原件与质量前置")
class AC_MAINT_016_CompletionRecordsTest extends WorkEvidenceFixture {
    String logs;

    Map<String, Object> record(int version, UUID image) {
        return new HashMap<>(
                Map.of(
                        "version",
                        version,
                        "photoId",
                        image,
                        "shutdownStart",
                        "2020-01-01T23:59:00+08:00",
                        "shutdownEnd",
                        "2020-01-02T00:17:00+08:00"));
    }

    @BeforeEach
    void prepare() throws Exception {
        setupActor();
        configure();
        id = pending();
        ok(id, "take", 4, Map.of());
        supply();
        var supplied = externalKinds();
        supplied.removeAll(Set.of(Kind.PHOTO, Kind.DOWNTIME));
        when(owner.supports()).thenReturn(supplied);
        ok(id, "start", 5, Map.of());
        logs = "/" + id + "/logs";
        detachedPhoto();
        authzJdbc.update("update sys.file_ref set removed=false where file_id=?", photo);
    }

    @Test
    @DisplayName("AC-MAINT-014 原设备跨零点停机十八分钟，原件编号进完工凭据，普通日志不改归属")
    void originalLog() throws Exception {
        act(id, "complete", 6, completionBody()).andExpect(status().isConflict());
        var saved = read(send(logs, record(6, photo)).andExpect(status().isOk()));
        assertThat(saved.path("version").asInt()).isEqualTo(7);
        var view =
                read(mockMvc.perform(get(BASE + logs).session(session)).andExpect(status().isOk()));
        assertThat(view.path("current").path("minutes").asLong()).isEqualTo(18);
        var original = view.path("current").path("id").asText();
        assertThat(original).isNotBlank();
        ok(id, "log", 7, Map.of("reason", "核对泵体"));
        ok(id, "complete", 8, completionBody());
        var proof =
                authzJdbc.queryForMap(
                        """
         select proof->>'photo' as image,proof->>'downtimeMinutes' as duration,
         proof->'sources'->'PHOTO'->>'id' as photo_ref,proof->'sources'->'DOWNTIME'->>'id' as time_ref
         from maint.wo_execution where wo_id=? and action='complete'
         """,
                        id);
        assertThat(proof)
                .containsEntry("image", photo.toString())
                .containsEntry("duration", "18")
                .containsEntry("photo_ref", original)
                .containsEntry("time_ref", original);
        verify(owner, never()).read(eq(Kind.PHOTO), any());
        verify(owner, never()).read(eq(Kind.DOWNTIME), any());
    }

    @Test
    @DisplayName("AC-MAINT-016 错图、起止颠倒、未来时间、无资格、迟到和解绑均不产生完工副作用")
    void rejectedLog() throws Exception {
        send(logs, record(6, UUID.randomUUID())).andExpect(status().isConflict());
        for (String t :
                List.of(
                        "2020-01-01T23:58:00+08:00",
                        "2020-01-02T01:00:01+08:00",
                        "2199-01-01T00:00:00+08:00")) {
            var body = record(6, photo);
            body.put("shutdownEnd", t);
            send(logs, body).andExpect(status().isBadRequest());
        }
        var worker = session;
        session = local();
        send(logs, record(6, photo)).andExpect(status().isForbidden());
        session = worker;
        assertThat(getOrder(id).path("version").asInt()).isEqualTo(6);
        send(logs, record(6, photo)).andExpect(status().isOk());
        send(logs, record(6, photo)).andExpect(status().isConflict());
        authzJdbc.update("update sys.file_ref set removed=true where file_id=?", photo);
        act(id, "complete", 7, completionBody()).andExpect(status().isConflict());
        assertThat(
                        authzJdbc.queryForObject(
                                "select count(*) from maint.wo_completion_record where wo_id=?",
                                Long.class,
                                id))
                .isOne();
        assertThat(getOrder(id).path("version").asInt()).isEqualTo(7);
    }

    @Test
    @DisplayName("AC-MAINT-016 返工进入新一轮后不能复用前一轮完工照片或时长")
    void noReuse() throws Exception {
        send(logs, record(6, photo)).andExpect(status().isOk());
        ok(id, "complete", 7, completionBody());
        // 只构造已退回的持久化边界，不签名、不伪造许可结论。
        authzJdbc.update(
                """
            insert into maint.wo_execution(wo_id,version,actor,acted_at,action,command,completion_id)
            select wo_id,9,?,clock_timestamp(),'accept-fail','{}'::jsonb,id from maint.wo_execution
            where wo_id=? and action='complete'
            """,
                users.approverUserId(),
                id);
        authzJdbc.update(
                "update maint.work_order set status='IN_PROGRESS',version=9 where id=?", id);
        act(id, "complete", 9, completionBody()).andExpect(status().isConflict());
        assertThat(
                        read(mockMvc.perform(get(BASE + logs).session(session))
                                        .andExpect(status().isOk()))
                                .path("current")
                                .asText(""))
                .isEmpty();
        send(logs, record(9, photo)).andExpect(status().isOk());
        assertThat(
                        authzJdbc.queryForObject(
                                "select count(distinct round_id) from maint.wo_completion_record where wo_id=?",
                                Long.class,
                                id))
                .isEqualTo(2L);
    }
}
