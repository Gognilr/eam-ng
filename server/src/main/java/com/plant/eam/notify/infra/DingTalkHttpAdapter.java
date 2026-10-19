package com.plant.eam.notify.infra;

import com.plant.eam.notify.domain.DingTalkBeforeSendException;
import com.plant.eam.notify.domain.DingTalkResultPolicy;
import com.plant.eam.notify.spi.DingTalkGateway;
import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.HexFormat;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

/** 官方 OAPI 的固定 HTTPS 适配器；不得记录请求、响应或异常原文。 */
@Component
public class DingTalkHttpAdapter implements DingTalkGateway {
    private static final String BASE = "https://oapi.dingtalk.com";
    private volatile HttpClient client;
    private final ObjectMapper mapper;
    private final Clock clock;
    private String cachedIdentity;
    private String cachedToken;
    private Instant expiresAt;

    @Autowired
    public DingTalkHttpAdapter(ObjectMapper mapper, Clock clock) {
        this(null, mapper, clock);
    }

    DingTalkHttpAdapter(HttpClient client, ObjectMapper mapper, Clock clock) {
        this.client = client;
        this.mapper = mapper;
        this.clock = clock;
    }

    @Override
    public JsonNode send(
            JsonNode secrets, long agentId, String target, String maskedText, Duration timeout) {
        var body =
                mapper.createObjectNode()
                        .put("agent_id", agentId)
                        .put("userid_list", target)
                        .put("to_all_user", false);
        body.putObject("msg").put("msgtype", "text").putObject("text").put("content", maskedText);
        return post("asyncsend_v2", secrets, body, timeout);
    }

    @Override
    public JsonNode progress(JsonNode secrets, long agentId, long taskId, Duration timeout) {
        return post(
                "getsendprogress",
                secrets,
                mapper.createObjectNode().put("agent_id", agentId).put("task_id", taskId),
                timeout);
    }

    @Override
    public JsonNode result(JsonNode secrets, long agentId, long taskId, Duration timeout) {
        return post(
                "getsendresult",
                secrets,
                mapper.createObjectNode().put("agent_id", agentId).put("task_id", taskId),
                timeout);
    }

    private JsonNode post(String operation, JsonNode secrets, JsonNode body, Duration timeout) {
        String token;
        try {
            token = token(secrets, timeout);
        } catch (RuntimeException exception) {
            throw new DingTalkBeforeSendException();
        }
        HttpRequest request =
                HttpRequest.newBuilder(
                                URI.create(
                                        BASE
                                                + "/topapi/message/corpconversation/"
                                                + operation
                                                + "?access_token="
                                                + encode(token)))
                        .timeout(timeout)
                        .header("Content-Type", "application/json; charset=utf-8")
                        .POST(
                                HttpRequest.BodyPublishers.ofString(
                                        mapper.writeValueAsString(body), StandardCharsets.UTF_8))
                        .build();
        JsonNode response = execute(request);
        if (!DingTalkResultPolicy.ok(response)) {
            synchronized (this) {
                cachedToken = null;
                expiresAt = null;
            }
        }
        // 不在发送方法里自动重发；是否收到合法 task_id 由持久化任务层判断。
        return response;
    }

    private synchronized String token(JsonNode secrets, Duration timeout) {
        String appKey = required(secrets, "appKey");
        String appSecret = required(secrets, "appSecret");
        String identity;
        try {
            identity =
                    HexFormat.of()
                            .formatHex(
                                    MessageDigest.getInstance("SHA-256")
                                            .digest(
                                                    (appKey + "\u0000" + appSecret)
                                                            .getBytes(StandardCharsets.UTF_8)));
        } catch (java.security.NoSuchAlgorithmException exception) {
            throw new IllegalStateException("钉钉凭据缓存不可用");
        }
        if (identity.equals(cachedIdentity)
                && cachedToken != null
                && expiresAt != null
                && clock.instant().isBefore(expiresAt)) return cachedToken;
        JsonNode response =
                execute(
                        HttpRequest.newBuilder(
                                        URI.create(
                                                BASE
                                                        + "/gettoken?appkey="
                                                        + encode(appKey)
                                                        + "&appsecret="
                                                        + encode(appSecret)))
                                .timeout(timeout)
                                .GET()
                                .build());
        if (!DingTalkResultPolicy.ok(response)
                || !response.path("access_token").isString()
                || response.path("access_token").asString().isBlank()
                || !response.path("expires_in").isIntegralNumber()
                || !response.path("expires_in").canConvertToLong()
                || response.path("expires_in").longValue() <= 0)
            throw new IllegalStateException("钉钉认证失败");
        cachedIdentity = identity;
        cachedToken = response.path("access_token").asString();
        expiresAt = clock.instant().plusSeconds(response.path("expires_in").longValue());
        return cachedToken;
    }

    private JsonNode execute(HttpRequest request) {
        try {
            HttpResponse<String> response =
                    client().send(
                                    request,
                                    HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
            if (response.statusCode() != java.net.HttpURLConnection.HTTP_OK)
                throw new IllegalStateException("钉钉 HTTP 调用失败");
            JsonNode value = mapper.readTree(response.body());
            if (value == null || !value.isObject()) throw new IllegalStateException("钉钉响应格式无效");
            return value;
        } catch (InterruptedException exception) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException("钉钉 HTTP 调用中断");
        } catch (Exception exception) {
            throw new IllegalStateException("钉钉 HTTP 调用失败");
        }
    }

    private static String required(JsonNode secrets, String field) {
        if (secrets == null
                || !secrets.path(field).isString()
                || secrets.path(field).asString().isBlank())
            throw new IllegalArgumentException("钉钉凭据不完整");
        return secrets.path(field).asString();
    }

    private static String encode(String value) {
        return URLEncoder.encode(value, StandardCharsets.UTF_8);
    }

    private synchronized HttpClient client() {
        // 默认关闭的集成不初始化网络资源；其他模块启动不依赖外部传输环境。
        if (client == null)
            client = HttpClient.newBuilder().followRedirects(HttpClient.Redirect.NEVER).build();
        return client;
    }
}
