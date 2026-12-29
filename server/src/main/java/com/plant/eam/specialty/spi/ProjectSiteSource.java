package com.plant.eam.specialty.spi;

import java.util.*;
import java.time.*;
import java.math.BigDecimal;

public interface ProjectSiteSource {
    boolean available(UUID project,UUID order,UUID location,UUID blind,String action,boolean completed);
}
