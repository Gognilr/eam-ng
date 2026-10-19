package com.plant.eam.ops.app;

import com.plant.eam.ops.domain.OpsErrors;
import org.springframework.http.ProblemDetail;

/** 维护拒写的应用层错误映射；规格：Q-266/Q-413。 */
public final class MaintenanceProblems {
    private MaintenanceProblems() {}

    public static ProblemDetail locked() {
        var error = OpsErrors.MAINTENANCE_LOCKED;
        var problem = ProblemDetail.forStatusAndDetail(error.status(), error.message());
        problem.setTitle(error.message());
        problem.setProperty("code", error.code());
        return problem;
    }
}
