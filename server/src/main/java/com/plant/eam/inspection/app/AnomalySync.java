package com.plant.eam.inspection.app;

import static com.plant.eam.inspection.api.AnomalyModel.*;
import static com.plant.eam.inspection.app.InspectionAccess.*;

import com.plant.eam.common.api.BizException;
import com.plant.eam.common.module.*;
import com.plant.eam.inspection.api.InspectionModel.Severity;
import com.plant.eam.inspection.app.AnomalyCommandService.Input;
import jakarta.validation.Validator;
import java.util.*;
import org.springframework.context.annotation.*;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.node.ObjectNode;

@Configuration(proxyBeanMethods = false)
class AnomalySync {
    static final Set<String> FIELD_ACTIONS = Set.of("onsite-fixed", "observe", "recheck-ok");

    private record Handler(
            String operationCode,
            AnomalyCommandService service,
            ObjectMapper json,
            Validator validator)
            implements SyncOperationHandler {
        public String moduleCode() {
            return "inspection";
        }

        public Set<String> allowedDeviceKinds() {
            return Set.of("EX_PHONE", "EX_PAD");
        }

        private Input parse(SyncExecutionContext ctx, Operation op, boolean suspect) {
            if (ctx == null
                    || op == null
                    || !operationCode.equals(op.operationCode())
                    || op.entityId() == null
                    || op.deviceTime() == null
                    || op.opId() == null
                    || !(op.payload() instanceof ObjectNode node)) throw bad();
            try {
                Input in;
                if ("insp.anomaly.handle".equals(operationCode)) {
                    var payload = node.deepCopy();
                    var action = payload.remove("action");
                    if (action == null
                            || !action.isTextual()
                            || !FIELD_ACTIONS.contains(action.asString())
                            || !payload.path("version").isIntegralNumber()) throw bad();
                    var command = json.treeToValue(payload, AnomalyHandling.class);
                    if (!validator.validate(command).isEmpty()) throw bad();
                    in =
                            new Input(
                                    op.opId(),
                                    op.entityId(),
                                    action.asString(),
                                    null,
                                    command,
                                    op.deviceTime(),
                                    suspect,
                                    ctx);
                } else {
                    if (node.has("foundAt")
                            || !node.path("level").isTextual()
                            || node.hasNonNull("itemVersion")
                                    && !node.get("itemVersion").isIntegralNumber()) throw bad();
                    var command = json.treeToValue(node, AnomalyReport.class);
                    var urgent = "insp.anomaly.urgent".equals(operationCode);
                    if (!validator.validate(command).isEmpty()
                            || urgent != (command.level() == Severity.URGENT)) throw bad();
                    in =
                            new Input(
                                    op.opId(),
                                    op.entityId(),
                                    urgent ? "urgent" : "report",
                                    command,
                                    null,
                                    op.deviceTime(),
                                    suspect,
                                    ctx);
                }
                var files = new HashSet<UUID>();
                for (var photo : in.photos())
                    if (photo.sha256() == null || !files.add(photo.fileId())) throw bad();
                if (files.size() != op.fileIds().size()
                        || !files.equals(new HashSet<>(op.fileIds()))) throw bad();
                return in;
            } catch (tools.jackson.core.JacksonException | IllegalArgumentException invalid) {
                throw bad();
            }
        }

        public ScopeDecision validateScope(SyncExecutionContext ctx, Operation op) {
            try {
                service.scope(parse(ctx, op, false));
                return new ScopeDecision(true, null, null);
            } catch (BizException error) {
                return new ScopeDecision(false, error.code(), error.getMessage());
            }
        }

        public Decision apply(SyncExecutionContext ctx, Operation op, boolean suspect) {
            Input in;
            try {
                in = parse(ctx, op, suspect);
            } catch (BizException invalid) {
                return new Decision(Decision.Status.REJECTED, invalid.code(), invalid.getMessage());
            }
            try {
                service.mobile(in);
            } catch (AnomalyCommandService.Refused invalid) {
                return new Decision(
                        Decision.Status.REJECTED,
                        invalid.failure.code(),
                        invalid.failure.getMessage());
            }
            String result =
                    in.report() == null
                            ? "已记录现场处置"
                            : "urgent".equals(in.action())
                                    ? "紧急异常已登记，抢修和隐患待接，通知未确认，请同时电话通知"
                                    : "异常已登记";
            return new Decision(
                    Decision.Status.APPLIED, null, suspect ? result + "，终端时间存疑" : result);
        }
    }

    @Bean
    SyncOperationHandler inspectionAnomalyReport(
            AnomalyCommandService service, ObjectMapper json, Validator validator) {
        return new Handler("insp.anomaly.report", service, json, validator);
    }

    @Bean
    SyncOperationHandler inspectionAnomalyUrgent(
            AnomalyCommandService service, ObjectMapper json, Validator validator) {
        return new Handler("insp.anomaly.urgent", service, json, validator);
    }

    @Bean
    SyncOperationHandler inspectionAnomalyHandle(
            AnomalyCommandService service, ObjectMapper json, Validator validator) {
        return new Handler("insp.anomaly.handle", service, json, validator);
    }
}
