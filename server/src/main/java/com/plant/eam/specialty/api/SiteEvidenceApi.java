package com.plant.eam.specialty.api;

import java.util.*;
import java.time.*;
import java.math.BigDecimal;
import tools.jackson.databind.JsonNode;

/** 核准资料由受控来源提供。缺件、冲突、过期和撤回均按未核实处理。 */
public interface SiteEvidenceApi {
    record Proof(UUID id,Instant from,Instant until,JsonNode facts){}
    Optional<Proof> read(UUID equipment,UUID location,UUID subject,String kind);
    Optional<Proof> authority(UUID equipment,UUID location,String action,String tier);
}
