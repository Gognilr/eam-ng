package com.plant.eam.inspection.app;

import static com.plant.eam.inspection.app.ExecutionInput.*;

import com.plant.eam.common.module.*;
import java.util.Set;
import org.springframework.context.annotation.*;

@Configuration(proxyBeanMethods = false)
class InspectionSync {
    private record Handler(String operationCode, InspectionExecution service)
            implements SyncOperationHandler {
        public String moduleCode() {
            return "inspection";
        }

        public Set<String> allowedDeviceKinds() {
            return Set.of("EX_PHONE", "EX_PAD");
        }

        public ScopeDecision validateScope(SyncExecutionContext context, Operation op) {
            return service.scope(operationCode, context, op);
        }

        public Decision apply(SyncExecutionContext context, Operation op, boolean timeSuspect) {
            return service.apply(operationCode, context, op, timeSuspect);
        }
    }

    @Bean
    SyncOperationHandler inspectionStart(InspectionExecution service) {
        return new Handler(START, service);
    }

    @Bean
    SyncOperationHandler inspectionCheckin(InspectionExecution service) {
        return new Handler(TAG, service);
    }

    @Bean
    SyncOperationHandler inspectionDamage(InspectionExecution service) {
        return new Handler(DAMAGE, service);
    }

    @Bean
    SyncOperationHandler inspectionSubmit(InspectionExecution service) {
        return new Handler(SUBMIT, service);
    }

    @Bean
    SyncOperationHandler inspectionFinish(InspectionExecution service) {
        return new Handler(FINISH, service);
    }
}
