package com.plant.eam.notify.infra;

import static org.assertj.core.api.Assertions.assertThat;

import com.plant.eam.notify.api.NotifyStreamEvent;
import java.time.OffsetDateTime;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.Test;

class NotifyWebSocketRegistryTest {

    @Test
    void sendsToRegisteredTargetsAndRemovesThemWhenRegistrationCloses() throws Exception {
        NotifyWebSocketRegistry registry = new NotifyWebSocketRegistry();
        UUID userId = UUID.randomUUID();
        NotifyStreamEvent event = event();
        var received = new java.util.concurrent.atomic.AtomicReference<NotifyStreamEvent>();

        AutoCloseable registration =
                registry.register(
                        userId,
                        pushed -> {
                            received.set(pushed);
                            return true;
                        });

        assertThat(registry.onlineUserIds()).containsExactly(userId);
        assertThat(registry.send(userId, event)).isTrue();
        assertThat(received.get()).isSameAs(event);

        registration.close();

        assertThat(registry.onlineUserIds()).isEmpty();
    }

    @Test
    void removesTargetsThatCannotWrite() {
        NotifyWebSocketRegistry registry = new NotifyWebSocketRegistry();
        UUID userId = UUID.randomUUID();
        registry.register(userId, ignored -> false);

        assertThat(registry.send(userId, event())).isFalse();
        assertThat(registry.onlineUserIds()).isEmpty();
    }

    private static NotifyStreamEvent event() {
        return new NotifyStreamEvent(
                "notify.app",
                UUID.randomUUID(),
                OffsetDateTime.parse("2026-09-29T00:00:00Z"),
                Map.of());
    }
}
