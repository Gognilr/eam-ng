package com.plant.eam.schedule.support;

import com.github.kagkarlsson.scheduler.task.helper.RecurringTask;
import com.github.kagkarlsson.scheduler.task.helper.Tasks;
import com.github.kagkarlsson.scheduler.task.schedule.Schedules;
import com.plant.eam.common.module.EamModule;
import com.plant.eam.common.module.ModuleDictionaryTypeDef;
import com.plant.eam.common.module.ModuleDocTypeDef;
import com.plant.eam.common.module.ModuleExtensionDef;
import com.plant.eam.common.module.ModuleJobDef;
import com.plant.eam.common.module.ModuleMenuDef;
import com.plant.eam.common.module.ModuleNotifyEventDef;
import com.plant.eam.common.module.ModulePermissionDef;
import com.plant.eam.common.module.ModuleRuleSetTypeDef;
import com.plant.eam.common.module.ModuleSyncDatasetDef;
import com.plant.eam.schedule.api.DueItem;
import com.plant.eam.schedule.spi.DueHandler;
import com.plant.eam.schedule.spi.RuntimeProvider;
import java.math.BigDecimal;
import java.time.Duration;
import java.time.OffsetDateTime;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;

@TestConfiguration(proxyBeanMethods = false)
public class ScheduleTestConfiguration {

    @Bean
    EamModule scheduleScenarioModule() {
        return new EamModule() {
            @Override
            public String code() {
                return "schedule-test";
            }

            @Override
            public String name() {
                return "周期模块验收夹具";
            }

            @Override
            public Set<String> dependsOn() {
                return Set.of();
            }

            @Override
            public boolean toggleable() {
                return true;
            }

            @Override
            public List<ModulePermissionDef> permissions() {
                return List.of();
            }

            @Override
            public List<ModuleMenuDef> menus() {
                return List.of();
            }

            @Override
            public List<ModuleRuleSetTypeDef> ruleSetTypes() {
                return List.of();
            }

            @Override
            public List<ModuleDictionaryTypeDef> dictionaryTypes() {
                return List.of();
            }

            @Override
            public List<ModuleNotifyEventDef> notifyEvents() {
                return List.of();
            }

            @Override
            public List<ModuleDocTypeDef> docTypes() {
                return List.of();
            }

            @Override
            public List<ModuleJobDef> jobs() {
                return List.of(
                        new ModuleJobDef("schedule-test.disabled-probe", "每天", "定时任务停用场景夹具", true));
            }

            @Override
            public List<ModuleExtensionDef> extensions() {
                return List.of();
            }

            @Override
            public List<ModuleSyncDatasetDef> syncDatasets() {
                return List.of();
            }

            @Override
            public String degradationNote() {
                return "仅用于周期验收";
            }
        };
    }

    @Bean
    RecurringTask<Void> scheduleScenarioTask(ScheduleScenarioFixtures fixtures) {
        return Tasks.recurring(
                        "schedule-test.disabled-probe", Schedules.fixedDelay(Duration.ofDays(1)))
                .execute((instance, context) -> fixtures.taskRuns().incrementAndGet());
    }

    @Bean
    @org.springframework.core.annotation.Order(0) // WP-3.4：仅显式导入本夹具的旧周期场景优先使用其可控输入。
    ScheduleScenarioFixtures scheduleScenarioFixtures() {
        return new ScheduleScenarioFixtures();
    }

    public static class ScheduleScenarioFixtures implements DueHandler, RuntimeProvider {

        private final List<DueItem> received = new CopyOnWriteArrayList<>();
        private final AtomicReference<BigDecimal> runtime = new AtomicReference<>(BigDecimal.ZERO);
        private final AtomicInteger taskRuns = new AtomicInteger();

        @Override
        public String ownerType() {
            return "SCHEDULE_TEST";
        }

        @Override
        public void onDue(List<DueItem> dues) {
            received.addAll(dues);
        }

        @Override
        public BigDecimal cumulativeHours(UUID equipmentId, OffsetDateTime at) {
            return runtime.get();
        }

        public List<DueItem> received() {
            return List.copyOf(received);
        }

        public void clearReceived() {
            received.clear();
        }

        public void runtime(BigDecimal value) {
            runtime.set(value);
        }

        public AtomicInteger taskRuns() {
            return taskRuns;
        }
    }
}
