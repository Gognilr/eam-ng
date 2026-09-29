package com.plant.eam.notify.infra;

import com.plant.eam.notify.api.NotifyStreamEvent;
import com.plant.eam.notify.spi.NotifyAppPushGateway;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArraySet;
import org.springframework.stereotype.Component;

@Component
public class NotifyWebSocketRegistry implements NotifyAppPushGateway {

    private final ConcurrentHashMap<UUID, CopyOnWriteArraySet<DeliveryTarget>> sessions =
            new ConcurrentHashMap<>();

    @Override
    public AutoCloseable register(UUID userId, DeliveryTarget target) {
        sessions.computeIfAbsent(userId, ignored -> new CopyOnWriteArraySet<>()).add(target);
        return () -> unregister(userId, target);
    }

    @Override
    public Set<UUID> onlineUserIds() {
        sessions.entrySet().removeIf(entry -> entry.getValue().isEmpty());
        return Set.copyOf(sessions.keySet());
    }

    @Override
    public boolean send(UUID userId, NotifyStreamEvent event) {
        CopyOnWriteArraySet<DeliveryTarget> userSessions = sessions.get(userId);
        if (userSessions == null || userSessions.isEmpty()) return false;
        boolean delivered = false;
        for (DeliveryTarget target : userSessions) {
            if (target.send(event)) delivered = true;
            else unregister(userId, target);
        }
        return delivered;
    }

    private void unregister(UUID userId, DeliveryTarget target) {
        CopyOnWriteArraySet<DeliveryTarget> userSessions = sessions.get(userId);
        if (userSessions == null) return;
        userSessions.remove(target);
        if (userSessions.isEmpty()) sessions.remove(userId, userSessions);
    }
}
