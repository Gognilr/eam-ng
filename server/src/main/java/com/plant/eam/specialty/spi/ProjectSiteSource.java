package com.plant.eam.specialty.spi;

import java.time.*;
import java.util.*;

public interface ProjectSiteSource {
    boolean available(
            UUID project, UUID order, UUID location, UUID blind, String action, boolean completed);
}
