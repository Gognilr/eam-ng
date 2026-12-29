package com.plant.eam.pm.api;

import java.util.*;
import java.time.*;
import java.math.BigDecimal;

public interface ProjectBacklogApi {
    record Pending(UUID id,int version,UUID equipment,String title,BigDecimal cost){}
    Pending pending(UUID id,int version);
    boolean completed(UUID id,UUID project,UUID order);
}
