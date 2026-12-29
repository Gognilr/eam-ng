package com.plant.eam.report.api;

import java.util.*;
import java.time.*;
import java.math.BigDecimal;

public interface ReportingSourceApi {
    record SourceRow(UUID id,int version,OffsetDateTime updated,Map<String,String> values,UUID owner,boolean major){}
    List<SourceRow> permitted(UUID actor,String kind,UUID source);
}
