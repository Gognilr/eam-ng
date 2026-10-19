package com.plant.eam.asset.scenario;

import static org.assertj.core.api.Assertions.*;

import com.plant.eam.common.api.BizException;
import com.plant.eam.org.api.OrgUnitReferenceApi;
import com.plant.eam.org.app.OrgUnitCommandService;
import com.plant.eam.org.spi.OrgQualificationLocationGuard;
import com.plant.eam.support.DemoIntegrationTest;
import com.plant.eam.support.PostgresTestSupport;
import java.time.Duration;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.*;
import org.junit.jupiter.api.*;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.IllegalTransactionStateException;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

@DemoIntegrationTest
@DisplayName("AC-ASSET-001 真实组织引用锁与停用并发，旧工单快照未验")
class AC_ASSET_001_LocationOrganizationConcurrencyTest extends PostgresTestSupport {
    @Autowired JdbcTemplate jdbc;
    @Autowired OrgUnitReferenceApi references;
    @Autowired OrgUnitCommandService organizations;
    @Autowired OrgQualificationLocationGuard qualifications;
    @Autowired PlatformTransactionManager manager;

    UUID organization() {
        UUID id = UUID.randomUUID();
        String type = id.toString().substring(0, 12);
        jdbc.update("insert into sys.org_type(code,name) values(?,?)", type, "并发测试组织类型");
        jdbc.update(
                "insert into sys.org_unit(id,path,depth,code,name,type_code) values(?,?,1,?,?,?)",
                id,
                "/" + id + "/",
                type,
                "并发测试组织",
                type);
        return id;
    }

    UUID insertLocation(UUID owner, String status) {
        UUID id = UUID.randomUUID();
        jdbc.update(
                "insert into asset.location(id,path,depth,node_type,code,name,owner_org_id,effective_owner_org_id,status) values(?,?,1,'AREA',?,'并发测试位置',?,?,?)",
                id,
                "/" + id + "/",
                id.toString().substring(0, 20),
                owner,
                owner,
                status);
        return id;
    }

    void await(CountDownLatch latch) {
        try {
            if (!latch.await(20, TimeUnit.SECONDS)) throw new IllegalStateException("并发交接超时");
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException("并发检查被中断", e);
        }
    }

    void assertBlocked(CompletableFuture<Integer> processId, Future<?> operation) throws Exception {
        int pid = processId.get(20, TimeUnit.SECONDS);
        long deadline = System.nanoTime() + Duration.ofSeconds(10).toNanos();
        while (System.nanoTime() < deadline) {
            if (Boolean.TRUE.equals(
                    jdbc.queryForObject(
                            "select cardinality(pg_blocking_pids(?)) > 0", Boolean.class, pid)))
                return;
            assertThat(operation.isDone()).as("组织行锁应阻塞对方事务").isFalse();
            Thread.sleep(10);
        }
        fail("未观察到真实数据库锁等待");
    }

    @Test
    void referenceFirstMakesOrganizationDisableWaitAndRejectCommittedUsage() throws Exception {
        UUID owner = organization();
        var ready = new CountDownLatch(1);
        var release = new CountDownLatch(1);
        var disablingPid = new CompletableFuture<Integer>();
        try (var executor = Executors.newFixedThreadPool(2)) {
            var writer =
                    executor.submit(
                            () ->
                                    new TransactionTemplate(manager)
                                            .execute(
                                                    status -> {
                                                        jdbc.execute(
                                                                "lock table asset.location in share row exclusive mode");
                                                        assertThat(references.lockActive(owner))
                                                                .isTrue();
                                                        UUID location =
                                                                insertLocation(owner, "ACTIVE");
                                                        ready.countDown();
                                                        await(release);
                                                        return location;
                                                    }));
            await(ready);
            var disable =
                    executor.submit(
                            () -> {
                                try {
                                    new TransactionTemplate(manager)
                                            .execute(
                                                    status -> {
                                                        disablingPid.complete(
                                                                jdbc.queryForObject(
                                                                        "select pg_backend_pid()",
                                                                        Integer.class));
                                                        return organizations.disable(
                                                                owner,
                                                                new OrgUnitCommandService
                                                                        .StatusChangeCommand(
                                                                        0, "并发检查"));
                                                    });
                                    return "ACCEPTED";
                                } catch (BizException error) {
                                    return error.code();
                                }
                            });
            try {
                assertBlocked(disablingPid, disable);
            } finally {
                release.countDown();
            }
            assertThat(writer.get(30, TimeUnit.SECONDS)).isNotNull();
            assertThat(disable.get(30, TimeUnit.SECONDS)).isEqualTo("ORG-004");
            assertThat(
                            jdbc.queryForObject(
                                    "select status from sys.org_unit where id=?",
                                    String.class,
                                    owner))
                    .isEqualTo("ACTIVE");
        } finally {
            release.countDown();
        }
    }

    @Test
    void disableFirstMakesReferenceWaitAndRejectDisabledOrganization() throws Exception {
        UUID owner = organization();
        var ready = new CountDownLatch(1);
        var release = new CountDownLatch(1);
        var writerPid = new CompletableFuture<Integer>();
        try (var executor = Executors.newFixedThreadPool(2)) {
            var disable =
                    executor.submit(
                            () ->
                                    new TransactionTemplate(manager)
                                            .execute(
                                                    status -> {
                                                        var result =
                                                                organizations.disable(
                                                                        owner,
                                                                        new OrgUnitCommandService
                                                                                .StatusChangeCommand(
                                                                                0, "并发检查"));
                                                        ready.countDown();
                                                        await(release);
                                                        return result;
                                                    }));
            await(ready);
            var writer =
                    executor.submit(
                            () ->
                                    new TransactionTemplate(manager)
                                            .execute(
                                                    status -> {
                                                        jdbc.execute(
                                                                "lock table asset.location in share row exclusive mode");
                                                        writerPid.complete(
                                                                jdbc.queryForObject(
                                                                        "select pg_backend_pid()",
                                                                        Integer.class));
                                                        boolean active =
                                                                references.lockActive(owner);
                                                        if (active) insertLocation(owner, "ACTIVE");
                                                        return active;
                                                    }));
            try {
                assertBlocked(writerPid, writer);
            } finally {
                release.countDown();
            }
            assertThat(disable.get(30, TimeUnit.SECONDS).status()).isEqualTo("DISABLED");
            assertThat(writer.get(30, TimeUnit.SECONDS)).isFalse();
            assertThat(
                            jdbc.queryForObject(
                                    "select count(*) from asset.location where effective_owner_org_id=?",
                                    Long.class,
                                    owner))
                    .isZero();
        } finally {
            release.countDown();
        }
    }

    @Test
    void referenceRequiresTransactionAndRejectsMissingOrDisabledOrganization() {
        UUID owner = organization();
        var readOnly = new TransactionTemplate(manager);
        readOnly.setReadOnly(true);
        assertThatThrownBy(() -> readOnly.execute(status -> references.lockActive(owner)))
                .isInstanceOf(IllegalTransactionStateException.class);
        assertThatThrownBy(() -> references.lockActive(owner))
                .isInstanceOf(IllegalTransactionStateException.class);
        new TransactionTemplate(manager)
                .executeWithoutResult(
                        status -> {
                            assertThat(references.lockActive(UUID.randomUUID())).isFalse();
                            assertThat(references.lockActive(null)).isFalse();
                        });
        organizations.disable(owner, new OrgUnitCommandService.StatusChangeCommand(0, "停用检查"));
        new TransactionTemplate(manager)
                .executeWithoutResult(status -> assertThat(references.lockActive(owner)).isFalse());
    }

    @Test
    void actualQualificationAdapterAcceptsOnlyExistingActiveLocations() {
        UUID active = insertLocation(null, "ACTIVE");
        UUID disabled = insertLocation(null, "DISABLED");
        assertThat(qualifications.allLocationsExist(List.of(active))).isTrue();
        assertThat(qualifications.allLocationsExist(List.of(active, disabled))).isFalse();
        assertThat(qualifications.allLocationsExist(List.of(UUID.randomUUID()))).isFalse();
        assertThat(qualifications.allLocationsExist(List.of())).isFalse();
    }
}
