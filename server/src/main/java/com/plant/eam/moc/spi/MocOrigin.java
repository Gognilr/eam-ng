package com.plant.eam.moc.spi;

import com.plant.eam.moc.api.MocModel.MocDraft;
import java.time.*;
import java.util.*;

public interface MocOrigin {
    String type();

    record Original(MocDraft draft, UUID author, UUID owner, String specialty, String domain) {}

    Original lock(UUID id, int version);
}
