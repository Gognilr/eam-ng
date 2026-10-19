package com.plant.eam.file.spi;

import java.util.UUID;

/** Q-496：普通业务对象拥有方；可读为纯探测，写回执必须为实际可信操作者。 */
public interface BusinessFileOwnerProvider {
    String docType();

    boolean canRead(UUID actorId, UUID docId);

    UUID requireWrite(UUID actorId, UUID docId);
}
