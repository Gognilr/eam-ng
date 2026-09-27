package com.plant.eam.notify.api;

import java.util.List;
import java.util.UUID;

public interface NotifyApi {
    void publish(NotifyCommand command);

    List<NotifyMessage> messages(UUID userId, int page, int size);

    long totalMessages(UUID userId);
}
