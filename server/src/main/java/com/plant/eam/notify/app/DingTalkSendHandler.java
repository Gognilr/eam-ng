package com.plant.eam.notify.app;

import com.plant.eam.integration.api.IntegrationDeliveryResult;
import com.plant.eam.integration.api.IntegrationExecutionContext;
import com.plant.eam.integration.api.IntegrationMessage;
import com.plant.eam.integration.spi.IntegrationMessageHandler;
import org.springframework.stereotype.Component;

@Component
class DingTalkSendHandler implements IntegrationMessageHandler {
    private final DingTalkDeliveryService service;

    DingTalkSendHandler(DingTalkDeliveryService service) {
        this.service = service;
    }

    public String integrationCode() {
        return "DINGTALK";
    }

    public String messageType() {
        return DingTalkDeliveryService.SEND;
    }

    public IntegrationDeliveryResult deliver(
            IntegrationExecutionContext context, IntegrationMessage message) {
        return service.send(context, message);
    }
}
