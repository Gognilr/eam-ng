package com.plant.eam.specialty.spi;

import java.time.*;
import java.util.*;

public interface NdtProjectSource {
    boolean includes(UUID project, int version, UUID equipment);
}
