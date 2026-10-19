package com.plant.eam.audit.scenario;

import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.*;

import com.plant.eam.audit.api.ChangeHistoryApi;
import com.plant.eam.audit.api.TrackChanges;
import com.plant.eam.audit.spi.SignatureIdentityPort;
import com.plant.eam.audit.spi.SignatureScopePort;
import com.plant.eam.audit.spi.TrackedMapper;
import com.plant.eam.support.*;
import java.util.*;
import org.junit.jupiter.api.*;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.transaction.annotation.Transactional;

@DemoIntegrationTest
@Transactional
class AC_AUD_001_ChangeHistoryTest extends PostgresTestSupport {
    @Autowired ChangeHistoryApi service;
    @Autowired JdbcTemplate jdbc;
    @Autowired org.springframework.transaction.PlatformTransactionManager transactions;
    @MockitoBean SignatureIdentityPort identity;
    @MockitoBean SignatureScopePort scope;

    @Test
    @DisplayName("AC-AUD-001 字段历史和更新共享事务；敏感值脱敏，无变化不追加")
    void recordsOnlyChangedFieldsAndMasksSecrets() {
        UUID id = UUID.randomUUID();
        when(identity.current())
                .thenReturn(new SignatureIdentityPort.Actor(UUID.randomUUID(), null, "测试操作者"));
        var old = new Item("old", "old-private");
        var changed = new Item("new", "new-private");
        var updates = new java.util.concurrent.atomic.AtomicInteger();
        TrackedMapper<Item> mapper =
                new TrackedMapper<>() {
                    public Item lock(UUID key) {
                        return old;
                    }

                    public boolean update(UUID key, Item value) {
                        updates.incrementAndGet();
                        return true;
                    }

                    public Map<String, Object> fields(Item value) {
                        return Map.of("name", value.name(), "privateNote", value.privateNote());
                    }
                };
        service.updateTracked(mapper, id, changed, "WEB", "测试原因");
        String diff =
                jdbc.queryForObject(
                        "select diff::text from sys.aud_change_log where entity_id = ?",
                        String.class,
                        id);
        assertThat(diff).contains("old", "new", "***").doesNotContain("old-private", "new-private");
        service.updateTracked(mapper, id, old, "WEB", null);
        assertThat(updates.get()).isEqualTo(2);
        assertThat(
                        jdbc.queryForObject(
                                "select count(*) from sys.aud_change_log where entity_id = ?",
                                Integer.class,
                                id))
                .isEqualTo(1);
        verify(scope, times(2)).requireWrite("AUD_TEST", id);
    }

    @Test
    @DisplayName("AC-AUD-001 历史追加失败时业务更新也回滚，不能留下无历史的变更")
    void rollsBackBusinessUpdateWhenHistoryAppendFails() {
        UUID id = UUID.randomUUID();
        when(identity.current())
                .thenReturn(new SignatureIdentityPort.Actor(UUID.randomUUID(), null, "测试操作者"));
        var transaction =
                new org.springframework.transaction.support.TransactionTemplate(transactions);
        transaction.setPropagationBehavior(
                org.springframework.transaction.TransactionDefinition.PROPAGATION_REQUIRES_NEW);
        transaction.executeWithoutResult(
                status -> {
                    jdbc.execute(
                            "create table if not exists demo.audit_tracked_item(id uuid primary key,name text not null)");
                    jdbc.update(
                            "insert into demo.audit_tracked_item(id,name) values(?,?)", id, "old");
                });
        TrackedMapper<Item> mapper =
                new TrackedMapper<>() {
                    public Item lock(UUID key) {
                        return jdbc.queryForObject(
                                "select name from demo.audit_tracked_item where id=? for update",
                                (rs, n) -> new Item(rs.getString(1), "private"),
                                key);
                    }

                    public boolean update(UUID key, Item value) {
                        return jdbc.update(
                                        "update demo.audit_tracked_item set name=? where id=?",
                                        value.name(),
                                        key)
                                == 1;
                    }

                    public Map<String, Object> fields(Item value) {
                        return Map.of("name", value.name(), "privateNote", value.privateNote());
                    }
                };
        assertThatThrownBy(
                        () ->
                                transaction.executeWithoutResult(
                                        status ->
                                                service.updateTracked(
                                                        mapper,
                                                        id,
                                                        new Item("new", "private"),
                                                        "WEB",
                                                        "x".repeat(301))))
                .isInstanceOf(org.springframework.dao.DataAccessException.class);
        assertThat(
                        jdbc.queryForObject(
                                "select name from demo.audit_tracked_item where id=?",
                                String.class,
                                id))
                .isEqualTo("old");
        assertThat(
                        jdbc.queryForObject(
                                "select count(*) from sys.aud_change_log where entity_id=?",
                                Integer.class,
                                id))
                .isZero();
    }

    @TrackChanges(
            entityType = "audit.test",
            docType = "AUD_TEST",
            fields = {"name", "privateNote"},
            sensitiveFields = {"privateNote"})
    record Item(String name, String privateNote) {}
}
