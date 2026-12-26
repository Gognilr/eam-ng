package com.plant.eam.maint.app;

import com.plant.eam.common.module.SyncOperationHandler;
import jakarta.validation.Validator;
import org.springframework.context.annotation.*;
import tools.jackson.databind.ObjectMapper;

/** B04 第 8 节，开工不注册为补传动作。 */
@Configuration(proxyBeanMethods = false)
class ExecutionSyncBindings {
    @Bean
    SyncOperationHandler takeWorkOrder(
            WorkOrderService orders,
            WorkOrderReceiptStore store,
            ObjectMapper json,
            Validator validator) {
        return new ExecutionSync("take", "maint:wo:take", orders, store, json, validator);
    }

    @Bean
    SyncOperationHandler logWorkOrder(
            WorkOrderService orders,
            WorkOrderReceiptStore store,
            ObjectMapper json,
            Validator validator) {
        return new ExecutionSync("log", "maint:wo:execute", orders, store, json, validator);
    }

    @Bean
    SyncOperationHandler completeWorkOrder(
            WorkOrderService orders,
            WorkOrderReceiptStore store,
            ObjectMapper json,
            Validator validator) {
        return new ExecutionSync("complete", "maint:wo:execute", orders, store, json, validator);
    }
}
