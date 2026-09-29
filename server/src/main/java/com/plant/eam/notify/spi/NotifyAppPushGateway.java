package com.plant.eam.notify.spi;

import com.plant.eam.notify.api.NotifyStreamEvent;
import java.util.Set;
import java.util.UUID;

/** 向当前已认证且在线的 App 会话推送通知。 */
public interface NotifyAppPushGateway {

    Set<UUID> onlineUserIds();

    AutoCloseable register(UUID userId, DeliveryTarget target);

    boolean send(UUID userId, NotifyStreamEvent event);

    @FunctionalInterface
    interface DeliveryTarget {
        boolean send(NotifyStreamEvent event);
    }
}
