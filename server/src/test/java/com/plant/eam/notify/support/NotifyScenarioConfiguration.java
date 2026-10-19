package com.plant.eam.notify.support;

import com.plant.eam.common.module.*;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneId;
import java.util.List;
import java.util.Set;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Primary;

@TestConfiguration
public class NotifyScenarioConfiguration {
    @Bean
    @Primary
    NotifyScenarioAppPushGateway notifyScenarioAppPushGateway() {
        return new NotifyScenarioAppPushGateway();
    }

    @Bean
    @Primary
    Clock notifyScenarioClock() {
        return Clock.fixed(Instant.parse("2026-09-29T15:00:00Z"), ZoneId.of("Asia/Shanghai"));
    }

    @Bean
    EamModule notifyScenarioModule() {
        return new EamModule() {
            @Override
            public String code() {
                return "notifytest";
            }

            @Override
            public String name() {
                return "通知验收场景";
            }

            @Override
            public Set<String> dependsOn() {
                return Set.of();
            }

            @Override
            public boolean toggleable() {
                return false;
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
                return List.of(
                        event(
                                "test.notify.due",
                                NotifyCategory.DUE,
                                List.of(
                                        variable(
                                                "dueDate",
                                                RuleFactType.DATE,
                                                NotifyVariableSensitivity.BUSINESS),
                                        variable(
                                                "docNumber",
                                                RuleFactType.STRING,
                                                NotifyVariableSensitivity.SAFE),
                                        variable(
                                                "equipmentName",
                                                RuleFactType.STRING,
                                                NotifyVariableSensitivity.BUSINESS),
                                        variable(
                                                "count",
                                                RuleFactType.INTEGER,
                                                NotifyVariableSensitivity.SAFE)),
                                true,
                                List.of()),
                        event(
                                "test.notify.urgent",
                                NotifyCategory.URGENT,
                                List.of(
                                        variable(
                                                "docNumber",
                                                RuleFactType.STRING,
                                                NotifyVariableSensitivity.SAFE),
                                        variable(
                                                "equipmentName",
                                                RuleFactType.STRING,
                                                NotifyVariableSensitivity.BUSINESS)),
                                false,
                                List.of()),
                        event(
                                "test.notify.todo",
                                NotifyCategory.TODO,
                                List.of(
                                        variable(
                                                "docNumber",
                                                RuleFactType.STRING,
                                                NotifyVariableSensitivity.SAFE)),
                                false,
                                List.of()),
                        event(
                                "test.notify.todo.completed",
                                NotifyCategory.RESULT,
                                List.of(
                                        variable(
                                                "docNumber",
                                                RuleFactType.STRING,
                                                NotifyVariableSensitivity.SAFE)),
                                false,
                                List.of("test.notify.todo")));
            }

            @Override
            public List<ModuleDocTypeDef> docTypes() {
                return List.of();
            }

            @Override
            public List<ModuleJobDef> jobs() {
                return List.of();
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
                return "仅用于自动化验收";
            }
        };
    }

    private static ModuleNotifyEventDef event(
            String code,
            NotifyCategory category,
            List<ModuleNotifyVariableDef> variables,
            boolean due,
            List<String> handles) {
        return new ModuleNotifyEventDef(code, category, variables, "DEMO_REQ", due, handles);
    }

    private static ModuleNotifyVariableDef variable(
            String code, RuleFactType type, NotifyVariableSensitivity sensitivity) {
        return new ModuleNotifyVariableDef(code, type, sensitivity);
    }
}
