package com.plant.eam.integration.support;

import com.plant.eam.contractor.app.IccPort;
import com.plant.eam.integration.api.IntegrationDeliveryResult;
import com.plant.eam.integration.api.IntegrationExecutionContext;
import com.plant.eam.integration.api.IntegrationMessage;
import com.plant.eam.integration.spi.IntegrationMessageHandler;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicInteger;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;

@TestConfiguration(proxyBeanMethods = false)
public class IntegrationTestConfiguration {

    @Bean
    IntegrationDeliveryFixtures integrationDeliveryFixtures() {
        return new IntegrationDeliveryFixtures();
    }

    @Bean
    IntegrationMessageHandler orderedScenarioHandler(IntegrationDeliveryFixtures fixtures) {
        return new IntegrationMessageHandler() {
            @Override
            public String integrationCode() {
                return "ACCESS_CONTROL";
            }

            @Override
            public String messageType() {
                return "ORDERED_SCENARIO";
            }

            @Override
            public IntegrationDeliveryResult deliver(
                    IntegrationExecutionContext context, IntegrationMessage message) {
                int attempt = fixtures.record(message);
                int sequence = message.payload().get("sequence").intValue();
                return new IntegrationDeliveryResult(sequence != 1 || attempt > 1, null, null, 200);
            }
        };
    }

    @Bean
    IntegrationMessageHandler failingScenarioHandler(IntegrationDeliveryFixtures fixtures) {
        return new IntegrationMessageHandler() {
            @Override
            public String integrationCode() {
                return "ACCESS_CONTROL";
            }

            @Override
            public String messageType() {
                return "FAIL_ALWAYS_SCENARIO";
            }

            @Override
            public IntegrationDeliveryResult deliver(
                    IntegrationExecutionContext context, IntegrationMessage message) {
                fixtures.record(message);
                return new IntegrationDeliveryResult(false, null, null, 503);
            }
        };
    }

    // 生产 IccBridge 已提供 ACCESS_CONTROL 连接测试。仅在厂商边界返回虚构联通结果。
    @Bean
    IccPort accessControlScenarioPort() {
        var port = org.mockito.Mockito.mock(IccPort.class);
        org.mockito.Mockito.when(
                        port.test(
                                org.mockito.ArgumentMatchers.any(
                                        IntegrationExecutionContext.class)))
                .thenReturn(true);
        return port;
    }

    public static class IntegrationDeliveryFixtures {

        private final CopyOnWriteArrayList<Attempt> attempts = new CopyOnWriteArrayList<>();
        private final ConcurrentHashMap<UUID, AtomicInteger> byMessage = new ConcurrentHashMap<>();

        public int record(IntegrationMessage message) {
            attempts.add(new Attempt(message.id(), message.messageType(), message.businessKey()));
            return byMessage
                    .computeIfAbsent(message.id(), ignored -> new AtomicInteger())
                    .incrementAndGet();
        }

        public List<Attempt> attempts() {
            return List.copyOf(attempts);
        }

        public void clear() {
            attempts.clear();
            byMessage.clear();
        }
    }

    public record Attempt(UUID messageId, String messageType, String businessKey) {}
}
