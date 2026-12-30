package com.plant.eam.report.app;

import com.plant.eam.print.spi.PrintDataProvider;
import java.util.*;
import org.springframework.beans.factory.ObjectProvider;
import tools.jackson.databind.*;

@org.springframework.stereotype.Component
class MonthlyPrint implements PrintDataProvider {
    private final ObjectProvider<MonthlyReports> reports;
    private final ObjectMapper json;

    MonthlyPrint(ObjectProvider<MonthlyReports> reports, ObjectMapper json) {
        this.reports = reports;
        this.json = json;
    }

    public String docType() {
        return "MONTHLY_REPORT";
    }

    public JsonNode model(UUID id) {
        var v = reports.getObject().read(id);
        if (!"PUBLISHED".equals(v.status())) throw ReportDesk.missing();
        return json.valueToTree(
                Map.of(
                        "number",
                        v.number(),
                        "period",
                        v.basis().edition().range().month().toString(),
                        "analysis",
                        v.basis().analysis(),
                        "suggestions",
                        v.basis().suggestions(),
                        "metrics",
                        v.basis().edition().indicators(),
                        "summary",
                        ReportFiles.summary(v.basis())));
    }
}
