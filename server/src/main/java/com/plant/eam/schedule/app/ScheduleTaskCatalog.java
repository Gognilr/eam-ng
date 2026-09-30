package com.plant.eam.schedule.app;

import com.github.kagkarlsson.scheduler.task.Task;
import com.github.kagkarlsson.scheduler.task.helper.OneTimeTask;
import com.plant.eam.common.module.EamModule;
import com.plant.eam.common.module.ModuleJobDef;
import java.util.List;
import java.util.Map;
import java.util.function.Function;
import java.util.stream.Collectors;
import org.springframework.stereotype.Component;

@Component
class ScheduleTaskCatalog {
    private final Map<String, String> ownerByJobCode;
    private final Map<String, Task<?>> taskByCode;

    ScheduleTaskCatalog(List<EamModule> modules, List<Task<?>> tasks) {
        Map<String, String> declared =
                modules.stream()
                        .flatMap(
                                module ->
                                        module.jobs().stream()
                                                .map(job -> Map.entry(job.code(), module.code())))
                        .collect(
                                Collectors.toMap(
                                        Map.Entry::getKey,
                                        Map.Entry::getValue,
                                        (first, second) -> {
                                            throw new IllegalStateException("定时任务编码重复");
                                        }));
        for (EamModule module : modules) {
            for (ModuleJobDef job : module.jobs()) {
                if (!job.code().startsWith(module.code() + ".")
                        || job.code().length() <= module.code().length() + 1) {
                    throw new IllegalStateException("定时任务编码必须以模块编码开头：" + job.code());
                }
            }
        }
        Map<String, Task<?>> registered =
                tasks.stream()
                        .collect(
                                Collectors.toMap(
                                        Task::getName,
                                        Function.identity(),
                                        (first, second) -> {
                                            throw new IllegalStateException("定时任务实现重复");
                                        }));
        if (!registered.keySet().equals(declared.keySet())) {
            throw new IllegalStateException(
                    "模块定时任务登记与实现不一致；未实现="
                            + declared.keySet().stream()
                                    .filter(code -> !registered.containsKey(code))
                                    .sorted()
                                    .toList()
                            + "；未登记="
                            + registered.keySet().stream()
                                    .filter(code -> !declared.containsKey(code))
                                    .sorted()
                                    .toList());
        }
        ownerByJobCode = Map.copyOf(declared);
        taskByCode = Map.copyOf(registered);
    }

    String ownerOf(String jobCode) {
        return ownerByJobCode.get(jobCode);
    }

    List<String> codes() {
        return ownerByJobCode.keySet().stream().sorted().toList();
    }

    List<Task<?>> tasks() {
        return List.copyOf(taskByCode.values());
    }

    Task<?> task(String jobCode) {
        return taskByCode.get(jobCode);
    }

    boolean isOneTime(String jobCode) {
        Task<?> task = taskByCode.get(jobCode);
        return task instanceof OneTimeTask<?>;
    }
}
