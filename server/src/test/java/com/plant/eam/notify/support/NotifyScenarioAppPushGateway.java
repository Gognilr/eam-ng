package com.plant.eam.notify.support;

import com.plant.eam.notify.api.NotifyStreamEvent;
import com.plant.eam.notify.spi.NotifyAppPushGateway;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicReference;

public final class NotifyScenarioAppPushGateway implements NotifyAppPushGateway {

    private final AtomicReference<Set<UUID>> onlineUsers = new AtomicReference<>(Set.of());
    private final AtomicReference<Boolean> sendSucceeds = new AtomicReference<>(true);
    private final CopyOnWriteArrayList<NotifyStreamEvent> sentEvents = new CopyOnWriteArrayList<>();

    @Override
    public Set<UUID> onlineUserIds() {
        return onlineUsers.get();
    }

    @Override
    public AutoCloseable register(UUID userId, DeliveryTarget target) {
        return () -> {};
    }

    @Override
    public boolean send(UUID userId, NotifyStreamEvent event) {
        if (!onlineUsers.get().contains(userId) || !sendSucceeds.get()) return false;
        sentEvents.add(event);
        return true;
    }

    public void setOnlineUsers(Set<UUID> userIds) {
        onlineUsers.set(Set.copyOf(userIds));
    }

    public void setSendSucceeds(boolean succeeds) {
        sendSucceeds.set(succeeds);
    }

    public List<NotifyStreamEvent> sentEvents() {
        return List.copyOf(sentEvents);
    }
}
