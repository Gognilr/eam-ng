package com.plant.eam.notify.app;

import com.github.kagkarlsson.scheduler.task.helper.OneTimeTask;
import com.github.kagkarlsson.scheduler.task.helper.RecurringTask;
import com.github.kagkarlsson.scheduler.task.helper.Tasks;
import com.github.kagkarlsson.scheduler.task.schedule.Schedules;
import java.time.Duration;
import java.time.LocalTime;
import java.time.ZoneId;
import java.util.Map;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

@Configuration
class NotifySchedulerConfiguration {

    @Bean
    RecurringTask<Void> notifyDispatchTask(NotifyService service) {
        return Tasks.recurring("notify.dispatch", Schedules.fixedDelay(Duration.ofSeconds(10)))
                .execute((instance, context) -> service.dispatchDue());
    }

    @Bean
    RecurringTask<Void> notifyDigestTask(NotifyService service) {
        return Tasks.recurring(
                        "notify.digest",
                        Schedules.daily(ZoneId.of("Asia/Shanghai"), LocalTime.of(8, 0)))
                .execute((instance, context) -> service.dispatchDigest());
    }

    @Bean
    OneTimeTask<Map<String, String>> notifyEscalationTask(NotifyEscalationService service) {
        return Tasks.oneTime("notify.escalation", mapType())
                .execute((instance, context) -> service.process(instance.getData()));
    }

    @Bean
    OneTimeTask<Map<String, String>> notifyRepeatTask(NotifyService service) {
        return Tasks.oneTime("notify.repeat", mapType())
                .execute((instance, context) -> service.repeat(UUIDs.parse(instance.getData())));
    }

    @SuppressWarnings("unchecked")
    private static Class<Map<String, String>> mapType() {
        return (Class<Map<String, String>>) (Class<?>) Map.class;
    }

    private static class UUIDs {
        private static java.util.UUID parse(Map<String, String> values) {
            if (values == null || values.get("messageId") == null) {
                throw new IllegalArgumentException("通知重复任务缺少消息编号");
            }
            return java.util.UUID.fromString(values.get("messageId"));
        }
    }
}
