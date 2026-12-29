package com.plant.eam.moc.spi;

import java.util.*;
import java.time.*;
import java.math.BigDecimal;

import com.plant.eam.moc.api.MocModel.MocDraft;
public interface MocOrigin {
    String type();
    record Original(MocDraft draft,UUID author,UUID owner,String specialty,String domain){}
    Original lock(UUID id,int version);
}
