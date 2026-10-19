package com.plant.eam.integration.app;

import com.plant.eam.common.CommonErrors;
import com.plant.eam.common.api.BizException;
import com.plant.eam.integration.api.IntegrationExecutionContext;
import com.plant.eam.integration.domain.IntegrationErrors;
import com.plant.eam.integration.spi.InboundMessageHandler;
import com.plant.eam.integration.spi.InboundRequestVerifier;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Duration;
import java.time.OffsetDateTime;
import java.util.List;
import java.util.Map;
import java.util.function.Function;
import java.util.stream.Collectors;
import org.springframework.stereotype.Service;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

@Service
public class IntegrationInboundService {

    private final IntegrationCatalog catalog;
    private final IntegrationExecutionContextService contextService;
    private final IntegrationLogService logService;
    private final Clock clock;
    private final ObjectMapper objectMapper;
    private final Map<String, InboundRequestVerifier> verifiers;
    private final Map<InboundHandlerKey, InboundMessageHandler> handlers;

    public IntegrationInboundService(
            IntegrationCatalog catalog,
            IntegrationExecutionContextService contextService,
            IntegrationLogService logService,
            Clock clock,
            ObjectMapper objectMapper,
            List<InboundRequestVerifier> verifiers,
            List<InboundMessageHandler> handlers) {
        this.catalog = catalog;
        this.contextService = contextService;
        this.logService = logService;
        this.clock = clock;
        this.objectMapper = objectMapper;
        this.verifiers =
                verifiers.stream()
                        .collect(
                                Collectors.toMap(
                                        InboundRequestVerifier::integrationCode,
                                        Function.identity(),
                                        (first, second) -> {
                                            throw new IllegalStateException(
                                                    "入站验证器重复：" + first.integrationCode());
                                        }));
        this.handlers =
                handlers.stream()
                        .collect(
                                Collectors.toMap(
                                        handler ->
                                                new InboundHandlerKey(
                                                        handler.integrationCode(),
                                                        handler.operation()),
                                        Function.identity(),
                                        (first, second) -> {
                                            throw new IllegalStateException(
                                                    "入站处理器重复："
                                                            + first.integrationCode()
                                                            + "/"
                                                            + first.operation());
                                        }));
    }

    public void accept(
            String integrationCode,
            String operation,
            String sourceAddress,
            Map<String, List<String>> headers,
            byte[] requestBody) {
        if (catalog.find(integrationCode) == null) {
            throw new BizException(IntegrationErrors.CONFIGURATION_NOT_FOUND);
        }
        OffsetDateTime startedAt = OffsetDateTime.now(clock);
        byte[] body = requestBody == null ? new byte[0] : requestBody;
        JsonNode requestSummary =
                objectMapper
                        .createObjectNode()
                        .put("operation", operation)
                        .put("bodyBytes", body.length);
        JsonNode responseSummary = null;
        boolean success = false;
        String error = null;
        RuntimeException failure = null;

        try {
            InboundRequestVerifier verifier = verifiers.get(integrationCode);
            if (verifier == null) {
                throw new BizException(IntegrationErrors.INBOUND_VERIFIER_UNAVAILABLE);
            }
            IntegrationExecutionContext context = contextService.load(integrationCode);
            if (!context.enabled()
                    || !verifier.verify(context, sourceAddress, headers, body.clone())) {
                throw new BizException(IntegrationErrors.INBOUND_VERIFIER_UNAVAILABLE);
            }
            InboundMessageHandler handler =
                    handlers.get(new InboundHandlerKey(integrationCode, operation));
            if (handler == null) {
                throw new BizException(IntegrationErrors.INBOUND_HANDLER_UNAVAILABLE);
            }
            JsonNode payload = objectMapper.readTree(new String(body, StandardCharsets.UTF_8));
            handler.handle(context, payload);
            responseSummary = objectMapper.createObjectNode().put("accepted", true);
            success = true;
        } catch (BizException exception) {
            failure = exception;
            error = "入站请求未通过验证或处理";
        } catch (JacksonException exception) {
            failure = new BizException(IntegrationErrors.CONFIGURATION_INVALID);
            error = "入站请求格式无效";
        } catch (Exception exception) {
            failure = new BizException(CommonErrors.INTERNAL_ERROR);
            error = "入站消息处理失败";
        }

        OffsetDateTime finishedAt = OffsetDateTime.now(clock);
        logService.record(
                integrationCode,
                "IN",
                "INBOUND_CALLBACK",
                null,
                requestSummary,
                responseSummary,
                null,
                Duration.between(startedAt, finishedAt),
                success,
                error);
        if (failure != null) {
            throw failure;
        }
    }

    private record InboundHandlerKey(String integrationCode, String operation) {}
}
