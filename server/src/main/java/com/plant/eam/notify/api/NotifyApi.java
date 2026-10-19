package com.plant.eam.notify.api;

import java.util.List;
import java.util.UUID;

public interface NotifyApi {
    void publish(NotifyCommand command);

    void publishEvent(NotifyEventCommand command);

    List<NotifyMessage> messages(UUID userId, int page, int size, Boolean unread, String category);

    default List<NotifyMessage> messages(UUID userId, int page, int size) {
        return messages(userId, page, size, null, null);
    }

    long totalMessages(UUID userId, Boolean unread, String category);

    default long totalMessages(UUID userId) {
        return totalMessages(userId, null, null);
    }

    void markRead(UUID userId, UUID messageId);

    void acknowledge(UUID userId, UUID messageId);

    void markAllRead(UUID userId);

    List<NotifyPreference> preferences(UUID userId);

    void savePreferences(UUID userId, List<NotifyPreference> preferences);

    void publishTest(UUID ruleId, UUID recipientId, String eventCode, String title, String body);
}
