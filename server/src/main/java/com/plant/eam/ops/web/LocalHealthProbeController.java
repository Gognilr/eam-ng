package com.plant.eam.ops.web;

import com.plant.eam.common.security.LocalHealthProbeAccess;
import io.swagger.v3.oas.annotations.Hidden;
import jakarta.servlet.http.HttpServletRequest;
import org.springframework.boot.health.actuate.endpoint.HealthEndpoint;
import org.springframework.core.env.Environment;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RestController;

/** Q-274：无会话本机探针只读总体健康，不能用于安装或升级验收。 */
@Hidden
@RestController
class LocalHealthProbeController {
    private final HealthEndpoint health;

    LocalHealthProbeController(HealthEndpoint health, Environment environment) {
        if (!"none"
                .equalsIgnoreCase(
                        environment.getProperty("server.forward-headers-strategy", "none"))) {
            throw new IllegalStateException("本机健康探针禁止启用转发头地址转换");
        }
        this.health = health;
    }

    @GetMapping(LocalHealthProbeAccess.PATH)
    ResponseEntity<ProbeStatus> probe(HttpServletRequest request) {
        if (!LocalHealthProbeAccess.allows(request)) {
            return ResponseEntity.status(404).header("Cache-Control", "no-store").build();
        }
        boolean up;
        try {
            up = "UP".equals(health.health().getStatus().getCode());
        } catch (RuntimeException exception) {
            // 探针不暴露依赖、配置、业务数据或异常文本；读取失败即不健康。
            up = false;
        }
        return ResponseEntity.status(up ? 200 : 503)
                .header("Cache-Control", "no-store")
                .body(new ProbeStatus(up ? "UP" : "DOWN"));
    }

    record ProbeStatus(String status) {}
}
