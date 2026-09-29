package com.plant.eam.integration.web;

import com.plant.eam.common.api.RequiresModule;
import com.plant.eam.integration.app.IntegrationInboundService;
import jakarta.servlet.http.HttpServletRequest;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Enumeration;
import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/v1/integration/inbound")
@RequiresModule("integration")
public class IntegrationInboundController {

    private final IntegrationInboundService inboundService;

    public IntegrationInboundController(IntegrationInboundService inboundService) {
        this.inboundService = inboundService;
    }

    @PostMapping("/{code}/{*operation}")
    public ResponseEntity<Void> receive(
            @PathVariable String code,
            @PathVariable String operation,
            @RequestBody(required = false) byte[] body,
            HttpServletRequest request) {
        inboundService.accept(
                code,
                stripLeadingSlash(operation),
                request.getRemoteAddr(),
                headers(request),
                body);
        return ResponseEntity.noContent().build();
    }

    private static String stripLeadingSlash(String value) {
        int index = 0;
        while (index < value.length() && value.charAt(index) == '/') {
            index++;
        }
        return value.substring(index);
    }

    private static Map<String, List<String>> headers(HttpServletRequest request) {
        Enumeration<String> names = request.getHeaderNames();
        if (names == null) {
            return Map.of();
        }
        List<String> headerNames = Collections.list(names);
        return headerNames.stream()
                .collect(
                        Collectors.toUnmodifiableMap(
                                name -> name,
                                name -> Collections.list(request.getHeaders(name)),
                                (first, second) -> {
                                    List<String> merged = new ArrayList<>(first);
                                    merged.addAll(second);
                                    return List.copyOf(merged);
                                }));
    }
}
