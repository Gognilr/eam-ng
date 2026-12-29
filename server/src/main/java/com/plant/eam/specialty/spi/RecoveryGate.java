package com.plant.eam.specialty.spi;

import java.util.*;
import java.time.*;
import java.math.BigDecimal;
import com.plant.eam.specialty.api.EnergyApi.EnergyFile;

/** 同回路和同点所有关联作业均已交回，且按步骤完成相应授权和解除。 */
public interface RecoveryGate {
    boolean released(EnergyFile contact,boolean actual);
}
