package com.plant.eam.moc.api;

import java.time.*;
import java.util.*;

/** 仅使用来源模块锁定的真实原件，定值须同时匹配联锁、来源及版本。 */
public interface MocApi {
    record CreateMocCmd(String source, UUID id, int version) {}

    record MocStatus(
            UUID id,
            int version,
            String state,
            String level,
            boolean permitted,
            boolean closed,
            String number) {
        public MocStatus(
                UUID id,
                int version,
                String state,
                String level,
                boolean permitted,
                boolean closed) {
            this(id, version, state, level, permitted, closed, null);
        }
    }

    UUID createFromSource(CreateMocCmd source);

    MocStatus status(UUID id, CreateMocCmd source, UUID object);

    void completed(String docType, UUID id);
}
