package com.plant.eam.specialty.spi;

import java.util.*;
import java.time.*;
import java.math.BigDecimal;

/** 来自获准的联锁原件。资料缺失或覆盖不完整返回空，不得用空集合表示全部在投。 */
public interface InterlockServiceHistory {
    record Interval(OffsetDateTime removed,OffsetDateTime restored){}
    record Evidence(boolean commissioned,List<Interval> intervals){}
    Optional<Evidence> at(UUID circuit,OffsetDateTime at);
}
