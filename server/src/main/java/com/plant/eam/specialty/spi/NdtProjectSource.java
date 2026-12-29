package com.plant.eam.specialty.spi;

import java.util.*;
import java.time.*;
import java.math.BigDecimal;

public interface NdtProjectSource {
    boolean includes(UUID project,int version,UUID equipment);
}
