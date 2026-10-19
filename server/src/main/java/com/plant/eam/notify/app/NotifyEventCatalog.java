package com.plant.eam.notify.app;

import com.plant.eam.common.api.BizException;
import com.plant.eam.common.module.EamModule;
import com.plant.eam.common.module.ModuleNotifyEventDef;
import com.plant.eam.common.module.ModuleNotifyVariableDef;
import com.plant.eam.common.module.ModuleRuleFactDef;
import com.plant.eam.common.module.RuleFactType;
import com.plant.eam.notify.api.NotifyEventCommand;
import com.plant.eam.notify.domain.NotifyErrors;
import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.time.ZonedDateTime;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.function.Function;
import java.util.stream.Collectors;
import org.springframework.stereotype.Component;

@Component
class NotifyEventCatalog {
    private final Map<String, ModuleNotifyEventDef> byCode;

    NotifyEventCatalog(List<EamModule> modules) {
        byCode =
                modules.stream()
                        .flatMap(module -> module.notifyEvents().stream())
                        .collect(
                                Collectors.toUnmodifiableMap(
                                        ModuleNotifyEventDef::code,
                                        Function.identity(),
                                        (first, second) -> {
                                            throw new IllegalStateException("通知事件编码重复");
                                        }));
    }

    List<ModuleNotifyEventDef> events() {
        return byCode.values().stream()
                .sorted(java.util.Comparator.comparing(ModuleNotifyEventDef::code))
                .toList();
    }

    ModuleNotifyEventDef require(String eventCode) {
        ModuleNotifyEventDef event = byCode.get(eventCode);
        if (event == null) throw new BizException(NotifyErrors.INVALID_EVENT);
        return event;
    }

    List<ModuleRuleFactDef> facts(String eventCode) {
        return require(eventCode).variables().stream()
                .map(
                        variable ->
                                new ModuleRuleFactDef(
                                        variable.code(),
                                        variable.code(),
                                        variable.type(),
                                        null,
                                        null,
                                        "通知事件变量",
                                        null))
                .toList();
    }

    Map<String, Object> validateAndNormalize(NotifyEventCommand command) {
        if (command == null || command.eventId() == null || blank(command.eventCode())) {
            throw new BizException(NotifyErrors.INVALID_EVENT);
        }
        ModuleNotifyEventDef event = require(command.eventCode());
        if (!java.util.Objects.equals(event.docType(), command.docType())
                && (command.docType() != null || command.docId() != null)) {
            throw new BizException(NotifyErrors.INVALID_EVENT);
        }
        Map<String, ModuleNotifyVariableDef> definitions =
                event.variables().stream()
                        .collect(
                                Collectors.toMap(
                                        ModuleNotifyVariableDef::code, Function.identity()));
        if (!definitions.keySet().containsAll(command.variables().keySet())) {
            throw new BizException(NotifyErrors.INVALID_EVENT);
        }
        Map<String, Object> normalized = new LinkedHashMap<>();
        for (ModuleNotifyVariableDef definition : event.variables()) {
            Object value = command.variables().get(definition.code());
            if (value == null) {
                if (definition.required()) throw new BizException(NotifyErrors.INVALID_EVENT);
                continue;
            }
            normalized.put(definition.code(), normalize(definition.type(), value));
        }
        return Map.copyOf(normalized);
    }

    private static Object normalize(RuleFactType type, Object value) {
        try {
            return switch (type) {
                case STRING, DICT -> requireString(value);
                case DICT_SET -> stringCollection(value);
                case NUMBER, MONEY -> number(value);
                case INTEGER -> integer(value);
                case BOOLEAN -> requireBoolean(value);
                case DATE ->
                        value instanceof LocalDate date
                                ? date
                                : LocalDate.parse(requireString(value));
                case DATETIME ->
                        value instanceof OffsetDateTime || value instanceof ZonedDateTime
                                ? value
                                : OffsetDateTime.parse(requireString(value));
                case ORG, LOCATION, CLASS, PERSON ->
                        value instanceof UUID id ? id : UUID.fromString(requireString(value));
            };
        } catch (RuntimeException exception) {
            if (exception instanceof BizException business) throw business;
            throw new BizException(NotifyErrors.INVALID_EVENT);
        }
    }

    private static String requireString(Object value) {
        if (value instanceof String text && !text.isBlank()) return text;
        throw new IllegalArgumentException();
    }

    private static Collection<String> stringCollection(Object value) {
        if (value instanceof Collection<?> values
                && values.stream().allMatch(String.class::isInstance)) {
            return values.stream().map(String.class::cast).toList();
        }
        throw new IllegalArgumentException();
    }

    private static BigDecimal number(Object value) {
        if (value instanceof Number number) return new BigDecimal(number.toString());
        throw new IllegalArgumentException();
    }

    private static Long integer(Object value) {
        if (value instanceof Number number)
            return new BigDecimal(number.toString()).longValueExact();
        throw new IllegalArgumentException();
    }

    private static Boolean requireBoolean(Object value) {
        if (value instanceof Boolean booleanValue) return booleanValue;
        throw new IllegalArgumentException();
    }

    private static boolean blank(String value) {
        return value == null || value.isBlank();
    }
}
