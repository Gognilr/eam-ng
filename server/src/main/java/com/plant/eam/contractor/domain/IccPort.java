package com.plant.eam.contractor.domain;

import com.plant.eam.contractor.app.GateForms.GateEvent;
import com.plant.eam.integration.api.IntegrationExecutionContext;
import java.time.*;
import java.util.*;

/** 待厂商协议授权。成功必须为远端对同一幂等号和目标的确认，不能以入队代替。 */
public interface IccPort {
    boolean test(IntegrationExecutionContext context);

    boolean apply(
            IntegrationExecutionContext context,
            UUID message,
            UUID person,
            String group,
            LocalDate end,
            String name,
            byte[] face);

    Map<String, LocalDate> grants(IntegrationExecutionContext context);

    List<GateEvent> pull(OffsetDateTime since);
}
