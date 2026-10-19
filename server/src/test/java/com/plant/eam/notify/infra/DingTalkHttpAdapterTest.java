package com.plant.eam.notify.infra;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.*;

import com.plant.eam.notify.domain.DingTalkBeforeSendException;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.Flow;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import tools.jackson.databind.ObjectMapper;

class DingTalkHttpAdapterTest {
    private final ObjectMapper mapper = new ObjectMapper();

    @Test
    void disabledIntegrationStartupDoesNotInitializeNetwork() {
        assertThat(new DingTalkHttpAdapter(mapper, Clock.systemUTC())).isNotNull();
    }

    @Test
    void officialRequestUsesSafeTextSingleTargetAndMemoryTokenCache() throws Exception {
        HttpClient client = mock(HttpClient.class);
        when(client.send(
                        any(),
                        org.mockito.ArgumentMatchers.<HttpResponse.BodyHandler<String>>any()))
                .thenReturn(
                        response(
                                200,
                                "{\"errcode\":0,\"access_token\":\"synthetic-token\",\"expires_in\":7200}"),
                        response(200, "{\"errcode\":0,\"task_id\":456}"),
                        response(200, "{\"errcode\":0,\"progress\":{\"status\":2}}"));
        var adapter =
                new DingTalkHttpAdapter(
                        client,
                        mapper,
                        Clock.fixed(Instant.parse("2026-09-29T00:00:00Z"), ZoneOffset.UTC));
        var credentials =
                mapper.readTree(
                        "{\"appKey\":\"synthetic-app\",\"appSecret\":\"synthetic-secret\"}");
        adapter.send(credentials, 123L, "synthetic-target", "您有 3 条提醒", Duration.ofSeconds(10));
        adapter.progress(credentials, 123L, 456L, Duration.ofSeconds(10));
        var requests = ArgumentCaptor.forClass(HttpRequest.class);
        verify(client, times(3)).send(requests.capture(), any());
        assertThat(requests.getAllValues().getFirst().method()).isEqualTo("GET");
        HttpRequest send = requests.getAllValues().get(1);
        assertThat(send.uri().getScheme()).isEqualTo("https");
        assertThat(send.uri().getHost()).isEqualTo("oapi.dingtalk.com");
        assertThat(send.uri().getPath()).isEqualTo("/topapi/message/corpconversation/asyncsend_v2");
        var body = mapper.readTree(body(send));
        assertThat(body.path("to_all_user").booleanValue()).isFalse();
        assertThat(body.path("userid_list").asString()).isEqualTo("synthetic-target");
        assertThat(body.path("msg").path("text").path("content").asString()).isEqualTo("您有 3 条提醒");
        assertThat(body.toString())
                .doesNotContain("appSecret", "synthetic-secret", "equipmentName", "docId");
        assertThat(send.timeout()).contains(Duration.ofSeconds(10));
    }

    @Test
    void tokenExpiresAccordingToOfficialResponseAndRefreshes() throws Exception {
        HttpClient client = mock(HttpClient.class);
        Clock clock = mock(Clock.class);
        when(clock.instant()).thenReturn(Instant.parse("2026-09-29T00:00:00Z"));
        when(client.send(
                        any(),
                        org.mockito.ArgumentMatchers.<HttpResponse.BodyHandler<String>>any()))
                .thenReturn(
                        response(
                                200,
                                "{\"errcode\":0,\"access_token\":\"synthetic-token\",\"expires_in\":1}"),
                        response(200, "{\"errcode\":0,\"task_id\":456}"),
                        response(
                                200,
                                "{\"errcode\":0,\"access_token\":\"synthetic-refreshed\",\"expires_in\":7200}"),
                        response(200, "{\"errcode\":0,\"progress\":{\"status\":2}}"));
        var adapter = new DingTalkHttpAdapter(client, mapper, clock);
        var credentials =
                mapper.readTree(
                        "{\"appKey\":\"synthetic-app\",\"appSecret\":\"synthetic-secret\"}");
        adapter.send(credentials, 123L, "synthetic-target", "您有提醒", Duration.ofSeconds(10));
        when(clock.instant()).thenReturn(Instant.parse("2026-09-29T00:00:02Z"));
        adapter.progress(credentials, 123L, 456L, Duration.ofSeconds(10));
        var requests = ArgumentCaptor.forClass(HttpRequest.class);
        verify(client, times(4)).send(requests.capture(), any());
        assertThat(requests.getAllValues().get(2).uri().getPath()).isEqualTo("/gettoken");
        assertThat(requests.getAllValues().get(3).uri().getQuery()).contains("synthetic-refreshed");
    }

    @Test
    void authenticationFailureDoesNotReachSendAndCanRecover() throws Exception {
        HttpClient client = mock(HttpClient.class);
        when(client.send(
                        any(),
                        org.mockito.ArgumentMatchers.<HttpResponse.BodyHandler<String>>any()))
                .thenReturn(
                        response(200, "{\"errcode\":88,\"errmsg\":\"synthetic-sensitive-error\"}"),
                        response(
                                200,
                                "{\"errcode\":0,\"access_token\":\"synthetic-token\",\"expires_in\":7200}"),
                        response(200, "{\"errcode\":0,\"task_id\":456}"));
        var adapter = new DingTalkHttpAdapter(client, mapper, Clock.systemUTC());
        var credentials =
                mapper.readTree(
                        "{\"appKey\":\"synthetic-app\",\"appSecret\":\"synthetic-secret\"}");
        assertThatThrownBy(
                        () ->
                                adapter.send(
                                        credentials,
                                        123L,
                                        "synthetic-target",
                                        "您有提醒",
                                        Duration.ofSeconds(10)))
                .isInstanceOf(DingTalkBeforeSendException.class)
                .hasNoCause()
                .hasMessageNotContaining("synthetic-sensitive-error");
        adapter.send(credentials, 123L, "synthetic-target", "您有提醒", Duration.ofSeconds(10));
        verify(client, times(3)).send(any(), any());
    }

    @Test
    void sendTimeoutOrRedirectIsSanitizedWithoutAutomaticRetry() throws Exception {
        for (boolean redirect : java.util.List.of(false, true)) {
            HttpClient client = mock(HttpClient.class);
            var first =
                    when(client.send(
                                    any(),
                                    org.mockito.ArgumentMatchers
                                            .<HttpResponse.BodyHandler<String>>any()))
                            .thenReturn(
                                    response(
                                            200,
                                            "{\"errcode\":0,\"access_token\":\"synthetic-token\",\"expires_in\":7200}"));
            if (redirect) first.thenReturn(response(302, "synthetic-sensitive-error"));
            else
                first.thenThrow(
                        new java.net.http.HttpTimeoutException("synthetic-sensitive-error"));
            var adapter = new DingTalkHttpAdapter(client, mapper, Clock.systemUTC());
            var credentials =
                    mapper.readTree(
                            "{\"appKey\":\"synthetic-app\",\"appSecret\":\"synthetic-secret\"}");
            assertThatThrownBy(
                            () ->
                                    adapter.send(
                                            credentials,
                                            123L,
                                            "synthetic-target",
                                            "您有提醒",
                                            Duration.ofSeconds(10)))
                    .isInstanceOf(IllegalStateException.class)
                    .hasNoCause()
                    .hasMessage("钉钉 HTTP 调用失败");
            verify(client, times(2)).send(any(), any());
        }
    }

    private static HttpResponse<String> response(int status, String body) {
        return new HttpResponse<>() {
            public int statusCode() {
                return status;
            }

            public HttpRequest request() {
                return HttpRequest.newBuilder(uri()).GET().build();
            }

            public java.util.Optional<HttpResponse<String>> previousResponse() {
                return java.util.Optional.empty();
            }

            public java.net.http.HttpHeaders headers() {
                return java.net.http.HttpHeaders.of(java.util.Map.of(), (name, value) -> true);
            }

            public String body() {
                return body;
            }

            public java.util.Optional<javax.net.ssl.SSLSession> sslSession() {
                return java.util.Optional.empty();
            }

            public java.net.URI uri() {
                return java.net.URI.create("https://oapi.dingtalk.com");
            }

            public HttpClient.Version version() {
                return HttpClient.Version.HTTP_2;
            }
        };
    }

    private static String body(HttpRequest request) {
        CompletableFuture<String> result = new CompletableFuture<>();
        var output = new java.io.ByteArrayOutputStream();
        request.bodyPublisher()
                .orElseThrow()
                .subscribe(
                        new Flow.Subscriber<ByteBuffer>() {
                            public void onSubscribe(Flow.Subscription subscription) {
                                subscription.request(Long.MAX_VALUE);
                            }

                            public void onNext(ByteBuffer buffer) {
                                byte[] bytes = new byte[buffer.remaining()];
                                buffer.get(bytes);
                                output.writeBytes(bytes);
                            }

                            public void onError(Throwable error) {
                                result.completeExceptionally(error);
                            }

                            public void onComplete() {
                                result.complete(output.toString(StandardCharsets.UTF_8));
                            }
                        });
        return result.join();
    }
}
