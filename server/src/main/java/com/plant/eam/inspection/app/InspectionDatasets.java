package com.plant.eam.inspection.app;

import static com.plant.eam.inspection.app.InspectionAccess.bad;

import com.plant.eam.common.module.ModuleSyncDatasetDef;
import com.plant.eam.common.module.SyncDatasetKind;
import com.plant.eam.common.module.SyncDatasetProvider;
import com.plant.eam.common.module.SyncExecutionContext;
import java.util.*;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/** Q-212：冻结资料及开放异常随本人的任务集合变化，均以任务编号比对窗口。 */
@Configuration(proxyBeanMethods = false)
public class InspectionDatasets {
    static final String SPECIALS = "insp.special-subtask";
    static final String TASKS = "insp.task";
    static final String ROUTES = "insp.route";
    static final String CHECKS = "insp.equip-item";
    static final String READINGS = "insp.last-value";
    static final String ANOMALIES = "insp.anomaly-open";

    public static final List<ModuleSyncDatasetDef> DEFINITIONS =
            List.of(
                    new ModuleSyncDatasetDef(
                            SPECIALS,
                            SyncDatasetKind.WINDOWED,
                            "本人单位专项检查清单",
                            Set.of("subtaskId", "version", "name", "dueAt", "items", "completed"),
                            Set.of("EX_PAD", "EX_PHONE")),
                    definition(
                            TASKS,
                            "本人作业组或岗位的巡检和主备切换任务",
                            "planId",
                            "name",
                            "layer",
                            "targetKind",
                            "targetId",
                            "targetVersion",
                            "windowStart",
                            "windowEnd",
                            "status",
                            "nfcRequired",
                            "hasMaterials",
                            "availableActions",
                            "shiftCode",
                            "shiftStart",
                            "shiftEnd"),
                    definition(ROUTES, "按任务冻结的现场点位和设备", "code", "name", "stops"),
                    definition(CHECKS, "任务实物及冻结的检查项与字典", "machines", "options"),
                    definition(READINGS, "任务适用测点上次可见的读数", "readings"),
                    definition(ANOMALIES, "本人任务实物范围内未消除的异常和复查标记", "anomalies"));

    private static ModuleSyncDatasetDef definition(String code, String scope, String... names) {
        var fields = new HashSet<>(List.of("taskId", "taskVersion", "planVersion"));
        fields.addAll(List.of(names));
        return new ModuleSyncDatasetDef(
                code, SyncDatasetKind.WINDOWED, scope, fields, Set.of("EX_PAD", "EX_PHONE"));
    }

    private record Provider(String datasetCode, InspectionWindow window)
            implements SyncDatasetProvider {
        public String moduleCode() {
            return "inspection";
        }

        public Page pullIncremental(
                SyncExecutionContext context, long cursor, long watermark, int limit) {
            throw bad();
        }

        public Page pullWindowed(
                SyncExecutionContext context, List<LocalVersion> localItems, int limit) {
            if (context == null || localItems == null || limit <= 0) throw bad();
            var local = new TreeMap<UUID, Long>();
            for (var item : localItems) {
                if (item == null
                        || item.id() == null
                        || item.version() < 0
                        || local.putIfAbsent(item.id(), item.version()) != null) throw bad();
            }
            var desired = window.rows(context, datasetCode);
            var deletes =
                    local.keySet().stream()
                            .filter(id -> !desired.containsKey(id))
                            .limit((long) limit + 1)
                            .toList();
            if (deletes.size() > limit)
                return new Page(List.of(), deletes.subList(0, limit), null, true, true);
            var changes = new ArrayList<Row>();
            for (var row : desired.values()) {
                if (Objects.equals(local.get(row.id()), row.version())) continue;
                if (changes.size() + deletes.size() == limit)
                    return new Page(changes, deletes, null, true, true);
                changes.add(row);
            }
            return new Page(changes, deletes, null, false, true);
        }
    }

    @Bean
    SyncDatasetProvider specialSubtaskWindow(InspectionWindow window) {
        return new Provider(SPECIALS, window);
    }

    @Bean
    SyncDatasetProvider inspectionTaskWindow(InspectionWindow window) {
        return new Provider(TASKS, window);
    }

    @Bean
    SyncDatasetProvider inspectionRouteWindow(InspectionWindow window) {
        return new Provider(ROUTES, window);
    }

    @Bean
    SyncDatasetProvider inspectionCheckWindow(InspectionWindow window) {
        return new Provider(CHECKS, window);
    }

    @Bean
    SyncDatasetProvider inspectionReadingWindow(InspectionWindow window) {
        return new Provider(READINGS, window);
    }

    @Bean
    SyncDatasetProvider inspectionAnomalyWindow(InspectionWindow window) {
        return new Provider(ANOMALIES, window);
    }
}
