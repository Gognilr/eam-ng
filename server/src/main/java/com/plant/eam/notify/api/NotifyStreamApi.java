package com.plant.eam.notify.api;

import java.util.UUID;
import java.util.function.Consumer;

public interface NotifyStreamApi {
    AutoCloseable subscribe(UUID userId, Consumer<NotifyStreamEvent> consumer);
}
